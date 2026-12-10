package com.checkout.payment.gateway.observability;

import static org.assertj.core.api.Assertions.assertThat;

import com.checkout.payment.gateway.observability.PaymentMetrics.BankResult;
import com.checkout.payment.gateway.observability.PaymentMetrics.ClaimResult;
import com.checkout.payment.gateway.observability.PaymentMetrics.Outcome;
import io.micrometer.core.instrument.Timer;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.NullSource;
import org.junit.jupiter.params.provider.ValueSource;

class PaymentMetricsTest {

  private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
  private final PaymentMetrics metrics = new PaymentMetrics(registry);

  private double processed(String outcome, String currency) {
    return registry.get(PaymentMetrics.PAYMENTS_PROCESSED)
        .tag("outcome", outcome).tag("currency", currency).counter().count();
  }

  @Test
  void whenPaymentIsProcessedThenItIsCountedByOutcomeAndCurrency() {
    metrics.paymentProcessed(Outcome.AUTHORIZED, "GBP");
    metrics.paymentProcessed(Outcome.AUTHORIZED, "GBP");
    metrics.paymentProcessed(Outcome.NO_DECISION_TIMEOUT, "EUR");

    assertThat(processed("authorized", "GBP")).isEqualTo(2);
    assertThat(processed("no_decision_timeout", "EUR")).isEqualTo(1);
  }

  @ParameterizedTest
  @NullSource
  @ValueSource(strings = {"XYZ", "gbp", "", "GBP "})
  void whenCurrencyIsNotSupportedThenItIsTaggedInvalid(String currency) {
    metrics.paymentProcessed(Outcome.REJECTED, currency);

    assertThat(processed("rejected", "invalid")).isEqualTo(1);
    assertThat(registry.find(PaymentMetrics.PAYMENTS_PROCESSED).counters()).hasSize(1);
  }

  @Test
  void whenBankRequestFinishesThenItIsTimedByResult() {
    Timer.Sample sample = metrics.startBankRequest();
    metrics.bankRequestFinished(sample, BankResult.HTTP_5XX);

    Timer timer = registry.get(PaymentMetrics.BANK_REQUESTS).tag("result", "http_5xx").timer();
    assertThat(timer.count()).isEqualTo(1);
  }

  @Test
  void whenIdempotencyKeyIsClaimedThenItIsCountedByResult() {
    metrics.idempotencyClaim(ClaimResult.REPLAYED);
    metrics.idempotencyClaim(ClaimResult.IN_PROGRESS);

    assertThat(registry.get(PaymentMetrics.IDEMPOTENCY_CLAIMS).tag("result", "replayed")
        .counter().count()).isEqualTo(1);
    assertThat(registry.get(PaymentMetrics.IDEMPOTENCY_CLAIMS).tag("result", "in_progress")
        .counter().count()).isEqualTo(1);
  }
}
