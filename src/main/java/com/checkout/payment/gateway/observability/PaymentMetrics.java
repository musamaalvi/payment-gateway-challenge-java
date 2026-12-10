package com.checkout.payment.gateway.observability;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.util.Locale;
import java.util.Set;
import org.springframework.stereotype.Component;

/**
 * The gateway's business metrics. All meter names and tag values live here, and every tag value
 * comes from a fixed set, so Merchant input can never create new time series.
 */
@Component
public class PaymentMetrics {

  public static final String PAYMENTS_PROCESSED = "payments.processed";
  public static final String BANK_REQUESTS = "acquiring_bank.requests";
  public static final String IDEMPOTENCY_CLAIMS = "idempotency.claims";

  static final String INVALID_CURRENCY = "invalid";
  private static final Set<String> CURRENCIES = Set.of("GBP", "USD", "EUR");

  /** How a Payment Request ended. Replays, 409s and 422s are not outcomes: nothing was processed. */
  public enum Outcome {
    AUTHORIZED, DECLINED, REJECTED, NO_DECISION_ERROR, NO_DECISION_TIMEOUT
  }

  /** What a single call to the Acquiring Bank returned. */
  public enum BankResult {
    AUTHORIZED, DECLINED, HTTP_4XX, HTTP_5XX, TIMEOUT, UNREACHABLE, UNREADABLE
  }

  public enum ClaimResult {
    NEW, REPLAYED, IN_PROGRESS, MISMATCH
  }

  private final MeterRegistry registry;

  public PaymentMetrics(MeterRegistry registry) {
    this.registry = registry;
  }

  /**
   * @param currency the currency the Merchant sent; anything other than a supported code is
   *     tagged {@code invalid}
   */
  public void paymentProcessed(Outcome outcome, String currency) {
    Counter.builder(PAYMENTS_PROCESSED)
        .description("Payment Requests by how they ended")
        .tag("outcome", tagValue(outcome))
        .tag("currency", currencyTag(currency))
        .register(registry)
        .increment();
  }

  public Timer.Sample startBankRequest() {
    return Timer.start(registry);
  }

  public void bankRequestFinished(Timer.Sample sample, BankResult result) {
    sample.stop(Timer.builder(BANK_REQUESTS)
        .description("Calls to the Acquiring Bank by result")
        .tag("result", tagValue(result))
        .publishPercentileHistogram()
        .register(registry));
  }

  public void idempotencyClaim(ClaimResult result) {
    Counter.builder(IDEMPOTENCY_CLAIMS)
        .description("Idempotency Key claims by result")
        .tag("result", tagValue(result))
        .register(registry)
        .increment();
  }

  // Set.of(...).contains(null) throws rather than returning false, hence the explicit null check.
  private static String currencyTag(String currency) {
    return currency != null && CURRENCIES.contains(currency) ? currency : INVALID_CURRENCY;
  }

  private static String tagValue(Enum<?> value) {
    return value.name().toLowerCase(Locale.ROOT);
  }
}
