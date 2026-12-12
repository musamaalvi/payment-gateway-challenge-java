package com.checkout.payment.gateway.service;

import com.checkout.payment.gateway.client.AcquiringBank;
import com.checkout.payment.gateway.client.BankOutcome;
import com.checkout.payment.gateway.client.BankOutcome.Decided;
import com.checkout.payment.gateway.client.BankOutcome.NoDecision;
import com.checkout.payment.gateway.client.BankOutcome.Reason;
import com.checkout.payment.gateway.enums.PaymentStatus;
import com.checkout.payment.gateway.exception.IdempotencyKeyInUseException;
import com.checkout.payment.gateway.exception.IdempotencyKeyMismatchException;
import com.checkout.payment.gateway.exception.NoDecisionException;
import com.checkout.payment.gateway.exception.PaymentNotFoundException;
import com.checkout.payment.gateway.exception.PaymentRejectedException;
import com.checkout.payment.gateway.model.Payment;
import com.checkout.payment.gateway.model.PaymentRequest;
import com.checkout.payment.gateway.model.ValidationError;
import com.checkout.payment.gateway.observability.LogFields;
import com.checkout.payment.gateway.observability.PaymentMetrics;
import com.checkout.payment.gateway.observability.PaymentMetrics.ClaimResult;
import com.checkout.payment.gateway.observability.PaymentMetrics.Outcome;
import com.checkout.payment.gateway.repository.IdempotencyStore;
import com.checkout.payment.gateway.repository.PaymentsRepository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;

@Service
public class PaymentGatewayService {

  private static final Logger LOG = LoggerFactory.getLogger(PaymentGatewayService.class);

  private final PaymentsRepository paymentsRepository;
  private final IdempotencyStore idempotencyStore;
  private final PaymentRequestValidator validator;
  private final AcquiringBank bank;
  private final PaymentMetrics metrics;

  public PaymentGatewayService(PaymentsRepository paymentsRepository,
      IdempotencyStore idempotencyStore, PaymentRequestValidator validator,
      AcquiringBank bank, PaymentMetrics metrics) {
    this.paymentsRepository = paymentsRepository;
    this.idempotencyStore = idempotencyStore;
    this.validator = validator;
    this.bank = bank;
    this.metrics = metrics;
  }

  public Payment getPaymentById(UUID id) {
    LOG.debug("Requesting access to payment with ID {}", id);
    Payment payment = paymentsRepository.get(id)
        .orElseThrow(() -> new PaymentNotFoundException(id.toString()));
    MDC.put(LogFields.PAYMENT_ID, payment.id().toString());
    return payment;
  }

  /**
   * Validates the request, asks the Acquiring Bank for a decision and stores the resulting
   * Payment. Nothing is stored if the request is Rejected or the bank gives no decision (see
   * docs/adr/0001).
   *
   * <p>With an Idempotency Key, a request already completed under that key is Replayed without
   * calling the bank. The key is released if the request is Rejected or the bank gives no
   * decision, so the Merchant can retry with it (see docs/adr/0002).
   *
   * @param idempotencyKey the Merchant's Idempotency Key, or null if none was sent
   */
  public ProcessedPayment processPayment(PaymentRequest request, String idempotencyKey) {
    List<ValidationError> errors = new ArrayList<>(validator.validate(request));
    errors.addAll(validator.validateIdempotencyKey(idempotencyKey));
    if (!errors.isEmpty()) {
      metrics.paymentProcessed(Outcome.REJECTED, request.currency());
      throw new PaymentRejectedException(errors);
    }

    if (idempotencyKey == null) {
      return new ProcessedPayment(authorizeAndStore(request, null), false);
    }

    MDC.put(LogFields.IDEMPOTENCY_KEY, idempotencyKey);
    Optional<UUID> earlierPayment = claim(idempotencyKey, request);
    if (earlierPayment.isPresent()) {
      Payment payment = getPaymentById(earlierPayment.get());
      LOG.info("Replaying payment {} for idempotency key {}", payment.id(), idempotencyKey);
      return new ProcessedPayment(payment, true);
    }

    Payment payment = authorizeAndStore(request, idempotencyKey);
    idempotencyStore.complete(idempotencyKey, payment.id());
    return new ProcessedPayment(payment, false);
  }

  private Optional<UUID> claim(String idempotencyKey, PaymentRequest request) {
    try {
      Optional<UUID> earlierPayment = idempotencyStore.claim(idempotencyKey, fingerprint(request));
      metrics.idempotencyClaim(earlierPayment.isPresent() ? ClaimResult.REPLAYED : ClaimResult.NEW);
      return earlierPayment;
    } catch (IdempotencyKeyInUseException e) {
      metrics.idempotencyClaim(ClaimResult.IN_PROGRESS);
      throw e;
    } catch (IdempotencyKeyMismatchException e) {
      metrics.idempotencyClaim(ClaimResult.MISMATCH);
      throw e;
    }
  }

  /**
   * Asks the bank and stores the Payment if it decided. On No Decision nothing is stored and the
   * Idempotency Key, if any, is released so the Merchant can retry. Only No Decision releases it:
   * once the bank has decided, a retry must never reach the bank again (docs/adr/0002).
   */
  private Payment authorizeAndStore(PaymentRequest request, String idempotencyKey) {
    BankOutcome outcome = bank.authorize(request);
    if (outcome instanceof NoDecision noDecision) {
      if (idempotencyKey != null) {
        idempotencyStore.release(idempotencyKey);
      }
      metrics.paymentProcessed(noDecision.reason() == Reason.TIMEOUT
          ? Outcome.NO_DECISION_TIMEOUT : Outcome.NO_DECISION_ERROR, request.currency());
      throw new NoDecisionException(noDecision.reason());
    }
    Decided decision = (Decided) outcome;

    String cardNumber = request.cardNumber();
    Payment payment = new Payment(
        UUID.randomUUID(),
        decision.authorized() ? PaymentStatus.AUTHORIZED : PaymentStatus.DECLINED,
        cardNumber.substring(cardNumber.length() - 4),
        request.expiryMonth(),
        request.expiryYear(),
        request.currency(),
        request.amount(),
        decision.authorizationCode());
    paymentsRepository.add(payment);

    MDC.put(LogFields.PAYMENT_ID, payment.id().toString());
    metrics.paymentProcessed(
        decision.authorized() ? Outcome.AUTHORIZED : Outcome.DECLINED, request.currency());
    LOG.info("Payment {} {}", payment.id(), payment.status());
    return payment;
  }

  // Hashes the parsed fields, so retries that differ only in JSON whitespace or field order match.
  // The fields are already validated, so none can contain the separator.
  private static String fingerprint(PaymentRequest request) {
    String fields = String.join("|",
        request.cardNumber(),
        request.expiryMonth().toString(),
        request.expiryYear().toString(),
        request.currency(),
        request.amount().toString(),
        request.cvv());
    try {
      byte[] hash = MessageDigest.getInstance("SHA-256")
          .digest(fields.getBytes(StandardCharsets.UTF_8));
      return HexFormat.of().formatHex(hash);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is not available", e);
    }
  }
}
