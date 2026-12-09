package com.checkout.payment.gateway.model;

import com.checkout.payment.gateway.enums.PaymentStatus;
import java.util.UUID;

/**
 * A Payment Request the Acquiring Bank has decided on. Holds only what may be stored: never the
 * full card number or the CVV.
 */
public record Payment(
    UUID id,
    PaymentStatus status,
    String cardNumberLastFour,
    int expiryMonth,
    int expiryYear,
    String currency,
    long amount,
    String authorizationCode) {
}
