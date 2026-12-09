package com.checkout.payment.gateway.exception;

/**
 * Another request with the same Idempotency Key is still being processed.
 */
public class IdempotencyKeyInUseException extends RuntimeException {

  public IdempotencyKeyInUseException(String key) {
    super("Idempotency key in progress: " + key);
  }
}
