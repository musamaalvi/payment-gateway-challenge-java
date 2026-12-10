package com.checkout.payment.gateway.observability;

/**
 * MDC keys added to every log line (see {@code logging.pattern.level}).
 */
public final class LogFields {

  public static final String REQUEST_ID = "request_id";
  public static final String PAYMENT_ID = "payment_id";
  public static final String IDEMPOTENCY_KEY = "idempotency_key";

  private LogFields() {
  }
}
