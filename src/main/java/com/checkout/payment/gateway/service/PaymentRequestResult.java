package com.checkout.payment.gateway.service;

import com.checkout.payment.gateway.client.BankOutcome.Reason;
import com.checkout.payment.gateway.model.Payment;
import com.checkout.payment.gateway.model.ValidationError;
import java.util.List;

/**
 * How a Payment Request ended. Every outcome the Merchant can see is one of these; only
 * {@link Created} and {@link Replayed} carry a Payment.
 */
public sealed interface PaymentRequestResult {

  /** The Acquiring Bank decided and a new Payment was stored. */
  record Created(Payment payment) implements PaymentRequestResult {
  }

  /** The Idempotency Key already produced this Payment; the bank was not asked again. */
  record Replayed(Payment payment) implements PaymentRequestResult {
  }

  /** The request was invalid; the bank was never asked and nothing was stored. */
  record Rejected(List<ValidationError> errors) implements PaymentRequestResult {
    public Rejected {
      errors = List.copyOf(errors);
    }
  }

  /** The bank gave no decision; nothing was stored and the Idempotency Key was released. */
  record NoDecision(Reason reason) implements PaymentRequestResult {
  }

  /** Another request with the same Idempotency Key is still being processed. */
  record KeyInUse() implements PaymentRequestResult {
  }

  /** The Idempotency Key was already used for a different Payment Request. */
  record KeyMismatch() implements PaymentRequestResult {
  }
}
