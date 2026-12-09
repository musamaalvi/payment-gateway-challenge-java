package com.checkout.payment.gateway.service;

import com.checkout.payment.gateway.model.Payment;

/**
 * The result of processing a Payment Request: the Payment, and whether it is a Replay of one an
 * earlier request with the same Idempotency Key already produced.
 */
public record ProcessedPayment(Payment payment, boolean replayed) {
}
