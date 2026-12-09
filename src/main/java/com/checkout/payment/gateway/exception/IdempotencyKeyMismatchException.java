package com.checkout.payment.gateway.exception;

/**
 * The Idempotency Key was already used for a different Payment Request.
 */
public class IdempotencyKeyMismatchException extends RuntimeException {

  public IdempotencyKeyMismatchException(String key) {
    super("Idempotency key reused for a different request: " + key);
  }
}
