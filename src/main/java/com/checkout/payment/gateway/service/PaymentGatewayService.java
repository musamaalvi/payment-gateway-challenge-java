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
import com.checkout.payment.gateway.observability.PaymentMetrics.Outcome;
import com.checkout.payment.gateway.repository.PaymentsRepository;
import com.checkout.payment.gateway.service.PaymentRequestResult.Created;
import com.checkout.payment.gateway.service.PaymentRequestResult.KeyInUse;
import com.checkout.payment.gateway.service.PaymentRequestResult.KeyMismatch;
import com.checkout.payment.gateway.service.PaymentRequestResult.Rejected;
import com.checkout.payment.gateway.service.PaymentRequestResult.Replayed;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.stereotype.Service;

@Service
public class PaymentGatewayService {

  private static final Logger LOG = LoggerFactory.getLogger(PaymentGatewayService.class);

  private final PaymentsRepository paymentsRepository;
  private final PaymentRequestValidator validator;
  private final Idempotency idempotency;
  private final AcquiringBank bank;
  private final PaymentMetrics metrics;

  public PaymentGatewayService(PaymentsRepository paymentsRepository,
      PaymentRequestValidator validator, Idempotency idempotency, AcquiringBank bank,
      PaymentMetrics metrics) {
    this.paymentsRepository = paymentsRepository;
    this.validator = validator;
    this.idempotency = idempotency;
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
   * <p>With an Idempotency Key, the request runs under {@link Idempotency}: a key already
   * completed is Replayed without calling the bank. A Rejected request never claims a key.
   *
   * @param idempotencyKey the Merchant's Idempotency Key, or null if none was sent
   * @return how the Payment Request ended; never throws for an expected outcome
   */
  public PaymentRequestResult processPayment(PaymentRequest request, String idempotencyKey) {
    return processPayment(request, Set.of(), idempotencyKey);
  }

  /**
   * As {@link #processPayment(PaymentRequest, String)}, for a request read from JSON where some
   * fields had the wrong JSON type. Those fields are Rejected along with every other error.
   *
   * @param invalidTypeFields JSON names of the fields that had the wrong type
   */
  public PaymentRequestResult processPayment(PaymentRequest request,
      Set<String> invalidTypeFields, String idempotencyKey) {
    PaymentRequestResult result = process(request, invalidTypeFields, idempotencyKey);
    record(result, request.currency());
    return result;
  }

  private PaymentRequestResult process(PaymentRequest request, Set<String> invalidTypeFields,
      String idempotencyKey) {
    List<ValidationError> errors =
        new ArrayList<>(validator.validate(request, invalidTypeFields));
    errors.addAll(validator.validateIdempotencyKey(idempotencyKey));
    if (!errors.isEmpty()) {
      return new Rejected(errors);
    }

    return idempotency.run(idempotencyKey, request, () -> authorizeAndStore(request));
  }

  /** Asks the bank and stores the Payment if it decided; on No Decision nothing is stored. */
  private PaymentRequestResult authorizeAndStore(PaymentRequest request) {
    BankOutcome outcome = bank.authorize(request);
    if (outcome instanceof BankOutcome.NoDecision noDecision) {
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
}
