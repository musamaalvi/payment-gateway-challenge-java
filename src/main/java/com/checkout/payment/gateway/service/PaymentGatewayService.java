package com.checkout.payment.gateway.service;

import com.checkout.payment.gateway.client.AcquiringBank;
import com.checkout.payment.gateway.client.BankOutcome;
import com.checkout.payment.gateway.client.BankOutcome.Decided;
import com.checkout.payment.gateway.client.BankOutcome.Reason;
import com.checkout.payment.gateway.enums.PaymentStatus;
import com.checkout.payment.gateway.exception.PaymentNotFoundException;
import com.checkout.payment.gateway.model.Payment;
import com.checkout.payment.gateway.model.PaymentRequest;
import com.checkout.payment.gateway.model.ValidationError;
import com.checkout.payment.gateway.observability.LogFields;
import com.checkout.payment.gateway.observability.PaymentMetrics;
import com.checkout.payment.gateway.observability.PaymentMetrics.ClaimResult;
import com.checkout.payment.gateway.observability.PaymentMetrics.Outcome;
import com.checkout.payment.gateway.repository.IdempotencyStore;
import com.checkout.payment.gateway.repository.IdempotencyStore.Claim;
import com.checkout.payment.gateway.repository.PaymentsRepository;
import com.checkout.payment.gateway.service.PaymentRequestResult.Created;
import com.checkout.payment.gateway.service.PaymentRequestResult.KeyInUse;
import com.checkout.payment.gateway.service.PaymentRequestResult.KeyMismatch;
import com.checkout.payment.gateway.service.PaymentRequestResult.Rejected;
import com.checkout.payment.gateway.service.PaymentRequestResult.Replayed;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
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
   * Payment. Nothing is stored if the request is Rejected or the bank gives No Decision (see
   * docs/adr/0001).
   *
   * <p>With an Idempotency Key, a request already completed under that key is Replayed without
   * calling the bank. The key is released only on No Decision, so the Merchant can retry with it
   * (see docs/adr/0002); a Rejected request never claims it.
   *
   * @param idempotencyKey the Merchant's Idempotency Key, or null if none was sent
   * @return how the Payment Request ended; never throws for an expected outcome
   */
  public PaymentRequestResult processPayment(PaymentRequest request, String idempotencyKey) {
    PaymentRequestResult result = process(request, idempotencyKey);
    record(result, request.currency());
    return result;
  }

  private PaymentRequestResult process(PaymentRequest request, String idempotencyKey) {
    List<ValidationError> errors = new ArrayList<>(validator.validate(request));
    errors.addAll(validator.validateIdempotencyKey(idempotencyKey));
    if (!errors.isEmpty()) {
      return new Rejected(errors);
    }

    if (idempotencyKey == null) {
      return authorizeAndStore(request, null);
    }

    MDC.put(LogFields.IDEMPOTENCY_KEY, idempotencyKey);
    Claim claim = idempotencyStore.claim(idempotencyKey, fingerprint(request));
    metrics.idempotencyClaim(claimResult(claim));
    if (claim instanceof Claim.Completed completed) {
      return new Replayed(getPaymentById(completed.paymentId()));
    }
    if (claim instanceof Claim.InProgress) {
      return new KeyInUse();
    }
    if (claim instanceof Claim.Mismatch) {
      return new KeyMismatch();
    }

    PaymentRequestResult result = authorizeAndStore(request, idempotencyKey);
    if (result instanceof Created created) {
      idempotencyStore.complete(idempotencyKey, created.payment().id());
    }
    return result;
  }

  /**
   * Asks the bank and stores the Payment if it decided. On No Decision nothing is stored and the
   * Idempotency Key, if any, is released so the Merchant can retry. Only No Decision releases it:
   * once the bank has decided, a retry must never reach the bank again (docs/adr/0002).
   */
  private PaymentRequestResult authorizeAndStore(PaymentRequest request, String idempotencyKey) {
    BankOutcome outcome = bank.authorize(request);
    if (outcome instanceof BankOutcome.NoDecision noDecision) {
      if (idempotencyKey != null) {
        idempotencyStore.release(idempotencyKey);
      }
      return new PaymentRequestResult.NoDecision(noDecision.reason());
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
    return new Created(payment);
  }

  // The one place a Payment Request's outcome is counted and logged. Replays and key conflicts
  // are not counted in payments.processed: no Payment Request was processed.
  private void record(PaymentRequestResult result, String currency) {
    if (result instanceof Created created) {
      Payment payment = created.payment();
      metrics.paymentProcessed(payment.status() == PaymentStatus.AUTHORIZED
          ? Outcome.AUTHORIZED : Outcome.DECLINED, currency);
      LOG.info("Payment {} {}", payment.id(), payment.status());
    } else if (result instanceof Replayed replayed) {
      LOG.info("Replaying payment {}", replayed.payment().id());
    } else if (result instanceof Rejected rejected) {
      metrics.paymentProcessed(Outcome.REJECTED, currency);
      LOG.info("Payment request rejected: {}", rejected.errors());
    } else if (result instanceof PaymentRequestResult.NoDecision noDecision) {
      metrics.paymentProcessed(noDecision.reason() == Reason.TIMEOUT
          ? Outcome.NO_DECISION_TIMEOUT : Outcome.NO_DECISION_ERROR, currency);
    } else if (result instanceof KeyInUse) {
      LOG.info("Idempotency key still in progress");
    } else if (result instanceof KeyMismatch) {
      LOG.warn("Idempotency key reused for a different request");
    }
  }

  private static ClaimResult claimResult(Claim claim) {
    if (claim instanceof Claim.Completed) {
      return ClaimResult.REPLAYED;
    }
    if (claim instanceof Claim.InProgress) {
      return ClaimResult.IN_PROGRESS;
    }
    if (claim instanceof Claim.Mismatch) {
      return ClaimResult.MISMATCH;
    }
    return ClaimResult.NEW;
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
