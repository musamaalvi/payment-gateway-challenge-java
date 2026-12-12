package com.checkout.payment.gateway.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.checkout.payment.gateway.client.BankOutcome.Reason;
import com.checkout.payment.gateway.enums.PaymentStatus;
import com.checkout.payment.gateway.model.Payment;
import com.checkout.payment.gateway.model.PaymentRequest;
import com.checkout.payment.gateway.observability.PaymentMetrics;
import com.checkout.payment.gateway.repository.IdempotencyStore;
import com.checkout.payment.gateway.repository.PaymentsRepository;
import com.checkout.payment.gateway.service.PaymentRequestResult.Created;
import com.checkout.payment.gateway.service.PaymentRequestResult.KeyInUse;
import com.checkout.payment.gateway.service.PaymentRequestResult.KeyMismatch;
import com.checkout.payment.gateway.service.PaymentRequestResult.NoDecision;
import com.checkout.payment.gateway.service.PaymentRequestResult.Replayed;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.junit.jupiter.api.Test;

/**
 * The Idempotency Key protocol through its one interface, {@link Idempotency#run}, with stub
 * attempts in place of the bank.
 */
class IdempotencyTest {

  private final PaymentsRepository payments = new PaymentsRepository();
  private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
  private final Idempotency idempotency =
      new Idempotency(new IdempotencyStore(), payments, new PaymentMetrics(registry));
  private final AtomicInteger attempts = new AtomicInteger();

  private static PaymentRequest request(long amount) {
    return new PaymentRequest("2222405343248877", 4, 2027, "GBP", amount, "123");
  }

  /** An attempt that stores and returns a new Payment, like the real one does on a decision. */
  private Supplier<PaymentRequestResult> creates() {
    return () -> {
      attempts.incrementAndGet();
      Payment payment = new Payment(UUID.randomUUID(), PaymentStatus.AUTHORIZED, "8877", 4, 2027,
          "GBP", 1050, "auth-1");
      payments.add(payment);
      return new Created(payment);
    };
  }

  private Supplier<PaymentRequestResult> noDecision() {
    return () -> {
      attempts.incrementAndGet();
      return new NoDecision(Reason.TIMEOUT);
    };
  }

  private double claims(String result) {
    Counter counter = registry.find(PaymentMetrics.IDEMPOTENCY_CLAIMS).tag("result", result)
        .counter();
    return counter == null ? 0 : counter.count();
  }

  @Test
  void whenThereIsNoKeyThenEveryRunAttempts() {
    idempotency.run(null, request(1050), creates());
    idempotency.run(null, request(1050), creates());

    assertThat(attempts).hasValue(2);
    assertThat(registry.find(PaymentMetrics.IDEMPOTENCY_CLAIMS).counters()).isEmpty();
  }

  @Test
  void whenTheKeyIsNewThenItAttemptsOnce() {
    PaymentRequestResult result = idempotency.run("key-1", request(1050), creates());

    assertThat(result).isInstanceOf(Created.class);
    assertThat(attempts).hasValue(1);
    assertThat(claims("new")).isEqualTo(1);
  }

  @Test
  void whenTheKeyCreatedAPaymentThenTheSameRequestIsReplayedWithoutAttempting() {
    Payment first = ((Created) idempotency.run("key-1", request(1050), creates())).payment();

    PaymentRequestResult retry = idempotency.run("key-1", request(1050), creates());

    assertThat(retry).isEqualTo(new Replayed(first));
    assertThat(attempts).hasValue(1);
    assertThat(claims("replayed")).isEqualTo(1);
  }

  @Test
  void whenTheKeyCreatedAPaymentThenADifferentRequestIsAMismatch() {
    idempotency.run("key-1", request(1050), creates());

    assertThat(idempotency.run("key-1", request(9900), creates())).isEqualTo(new KeyMismatch());
    assertThat(attempts).hasValue(1);
    assertThat(claims("mismatch")).isEqualTo(1);
  }

  @Test
  void whenTheAttemptGaveNoDecisionThenTheKeyIsReleasedForARetry() {
    assertThat(idempotency.run("key-1", request(1050), noDecision()))
        .isEqualTo(new NoDecision(Reason.TIMEOUT));

    assertThat(idempotency.run("key-1", request(1050), creates())).isInstanceOf(Created.class);
    assertThat(attempts).hasValue(2);
  }

  @Test
  void whenTheAttemptGaveNoDecisionThenTheKeyCanEvenBeUsedForADifferentRequest() {
    idempotency.run("key-1", request(1050), noDecision());

    assertThat(idempotency.run("key-1", request(9900), creates())).isInstanceOf(Created.class);
  }

  // The concurrent case, without threads: the attempt itself sends the same key again while the
  // first run still holds it.
  @Test
  void whenTheSameKeyArrivesWhileAnAttemptIsRunningThenItIsInUse() {
    AtomicReference<PaymentRequestResult> concurrent = new AtomicReference<>();
    Supplier<PaymentRequestResult> attemptThatRetriesMidway = () -> {
      concurrent.set(idempotency.run("key-1", request(1050), creates()));
      return creates().get();
    };

    PaymentRequestResult first = idempotency.run("key-1", request(1050),
        attemptThatRetriesMidway);

    assertThat(first).isInstanceOf(Created.class);
    assertThat(concurrent.get()).isEqualTo(new KeyInUse());
    assertThat(attempts).hasValue(1);
    assertThat(claims("in_progress")).isEqualTo(1);
  }

  // Regression: the key used to be released on any exception, so a failure after the bank had
  // decided (here, storage failing) let a retry reach the bank a second time.
  @Test
  void whenTheAttemptThrowsThenTheKeyStaysClaimedSoARetryNeverAttemptsAgain() {
    assertThatThrownBy(() -> idempotency.run("key-1", request(1050), () -> {
      attempts.incrementAndGet();
      throw new IllegalStateException("storage unavailable");
    })).isInstanceOf(IllegalStateException.class);

    assertThat(idempotency.run("key-1", request(1050), creates())).isEqualTo(new KeyInUse());
    assertThat(attempts).hasValue(1);
  }
}
