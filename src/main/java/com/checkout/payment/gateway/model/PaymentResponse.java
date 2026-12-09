package com.checkout.payment.gateway.model;

import com.checkout.payment.gateway.enums.PaymentStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.UUID;

/**
 * The view of a Payment returned to the Merchant, both when it is processed and when it is
 * retrieved.
 */
public record PaymentResponse(
    UUID id,
    PaymentStatus status,
    String cardNumberLastFour,
    @Schema(example = "4", minimum = "1", maximum = "12") int expiryMonth,
    @Schema(example = "2030") int expiryYear,
    String currency,
    long amount) {

  public static PaymentResponse from(Payment payment) {
    return new PaymentResponse(
        payment.id(),
        payment.status(),
        payment.cardNumberLastFour(),
        payment.expiryMonth(),
        payment.expiryYear(),
        payment.currency(),
        payment.amount());
  }
}
