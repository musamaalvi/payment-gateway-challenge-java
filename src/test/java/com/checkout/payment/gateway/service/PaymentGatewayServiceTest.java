package com.checkout.payment.gateway.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.checkout.payment.gateway.client.BankOutcome;
import com.checkout.payment.gateway.client.BankOutcome.Decided;
import com.checkout.payment.gateway.client.BankOutcome.Reason;
import com.checkout.payment.gateway.client.FakeAcquiringBank;
import com.checkout.payment.gateway.enums.PaymentStatus;
import com.checkout.payment.gateway.model.Payment;
import com.checkout.payment.gateway.model.PaymentRequest;
import com.checkout.payment.gateway.model.ValidationError;
import com.checkout.payment.gateway.observability.PaymentMetrics;
import com.checkout.payment.gateway.repository.IdempotencyStore;
import com.checkout.payment.gateway.repository.PaymentsRepository;
import com.checkout.payment.gateway.service.PaymentRequestResult.Created;
import com.checkout.payment.gateway.service.PaymentRequestResult.KeyInUse;
import com.checkout.payment.gateway.service.PaymentRequestResult.KeyMismatch;
import com.checkout.payment.gateway.service.PaymentRequestResult.NoDecision;
import com.checkout.payment.gateway.service.PaymentRequestResult.Rejected;
import com.checkout.payment.gateway.service.PaymentRequestResult.Replayed;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;

/**
 * The payment flow against an in-memory Acquiring Bank: no Spring, no HTTP, no waiting. Every
 * outcome is a {@link PaymentRequestResult}, so each test asserts on the value returned.
 */
class PaymentGatewayServiceTest {

  private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-07T10:00:00Z"),
      ZoneOffset.UTC);

  /** Records what was stored, and can be told to fail. */
  private static class RecordingPaymentsRepository extends PaymentsRepository {
    final List<Payment> added = new ArrayList<>();
    boolean failOnAdd;

    @Override
    public void add(Payment payment) {
      if (failOnAdd) {
        throw new IllegalStateException("storage unavailable");
      }
      added.add(payment);
      super.add(payment);
    }
  }

  private final FakeAcquiringBank bank = new FakeAcquiringBank();
  private final RecordingPaymentsRepository payments = new RecordingPaymentsRepository();
  private final SimpleMeterRegistry registry = new SimpleMeterRegistry();
  private final PaymentGatewayService service = new PaymentGatewayService(
      payments, new IdempotencyStore(), new PaymentRequestValidator(CLOCK, 10), bank,
      new PaymentMetrics(registry));

  private static PaymentRequest validRequest() {
    return new PaymentRequest("2222405343248877", 4, 2027, "GBP", 1050L, "123");
  }

  private static PaymentRequest validRequest(long amount) {
    return new PaymentRequest("2222405343248877", 4, 2027, "GBP", amount, "123");
  }

  private double processed(String outcome) {
    Counter counter = registry.find(PaymentMetrics.PAYMENTS_PROCESSED).tag("outcome", outcome)
        .counter();
    return counter == null ? 0 : counter.count();
  }

  private double processedTotal() {
    return registry.find(PaymentMetrics.PAYMENTS_PROCESSED).counters().stream()
        .mapToDouble(Counter::count).sum();
  }

  @Test
  void whenBankAuthorizesThenAnAuthorizedPaymentIsCreatedAndCounted() {
    bank.willReturn(new Decided(true, "auth-1"));

    PaymentRequestResult result = service.processPayment(validRequest(), null);

    assertThat(result).isInstanceOf(Created.class);
    Payment payment = ((Created) result).payment();
    assertThat(payment.status()).isEqualTo(PaymentStatus.AUTHORIZED);
    assertThat(payment.cardNumberLastFour()).isEqualTo("8877");
    assertThat(payment.authorizationCode()).isEqualTo("auth-1");
    assertThat(payments.added).containsExactly(payment);
    assertThat(processed("authorized")).isEqualTo(1);
  }

  @Test
  void whenBankDeclinesThenADeclinedPaymentIsCreatedAndCounted() {
    bank.willReturn(new Decided(false, ""));

    PaymentRequestResult result = service.processPayment(validRequest(), null);

    assertThat(((Created) result).payment().status()).isEqualTo(PaymentStatus.DECLINED);
    assertThat(payments.added).hasSize(1);
    assertThat(processed("declined")).isEqualTo(1);
  }

  @Test
  void whenRequestIsInvalidThenItIsRejectedWithoutAskingTheBank() {
    PaymentRequestResult result = service.processPayment(validRequest(0), "k".repeat(256));

    assertThat(result).isInstanceOf(Rejected.class);
    assertThat(((Rejected) result).errors()).extracting(ValidationError::field)
        .containsExactly("amount", "Idempotency-Key");
    assertThat(bank.calls()).isZero();
    assertThat(payments.added).isEmpty();
    assertThat(processed("rejected")).isEqualTo(1);
  }

  @ParameterizedTest
  @EnumSource(Reason.class)
  void whenBankGivesNoDecisionThenNothingIsStoredAndTheReasonIsReturned(Reason reason) {
    bank.willReturn(new BankOutcome.NoDecision(reason));

    PaymentRequestResult result = service.processPayment(validRequest(), null);

    assertThat(result).isEqualTo(new NoDecision(reason));
    assertThat(payments.added).isEmpty();
    assertThat(processed("no_decision_" + reason.name().toLowerCase())).isEqualTo(1);
  }

  @Test
  void whenBankGaveNoDecisionThenARetryWithTheSameKeyReachesTheBankAgain() {
    bank.willReturn(new BankOutcome.NoDecision(Reason.TIMEOUT));
    assertThat(service.processPayment(validRequest(), "key-1")).isInstanceOf(NoDecision.class);

    bank.willReturn(new Decided(true, "auth-1"));
    PaymentRequestResult retry = service.processPayment(validRequest(), "key-1");

    assertThat(retry).isInstanceOf(Created.class);
    assertThat(bank.calls()).isEqualTo(2);
  }

  @Test
  void whenRequestWasRejectedThenACorrectedRetryWithTheSameKeyIsProcessed() {
    assertThat(service.processPayment(validRequest(0), "key-1")).isInstanceOf(Rejected.class);

    assertThat(service.processPayment(validRequest(1050), "key-1")).isInstanceOf(Created.class);
  }

  @Test
  void whenBankDecidedThenARetryIsReplayedWithoutCallingTheBankOrCountingAgain() {
    Payment first = ((Created) service.processPayment(validRequest(), "key-1")).payment();
    double countedAfterFirst = processedTotal();

    PaymentRequestResult retry = service.processPayment(validRequest(), "key-1");

    assertThat(retry).isEqualTo(new Replayed(first));
    assertThat(bank.calls()).isEqualTo(1);
    assertThat(processedTotal()).isEqualTo(countedAfterFirst);
  }

  @Test
  void whenKeyIsReusedForADifferentRequestThenItIsAMismatch() {
    service.processPayment(validRequest(1050), "key-1");

    assertThat(service.processPayment(validRequest(9900), "key-1"))
        .isEqualTo(new KeyMismatch());
    assertThat(bank.calls()).isEqualTo(1);
  }

  // Regression: the key used to be released on any exception, so a failure after the bank had
  // decided let a retry reach the bank a second time. Only No Decision may release it.
  @Test
  void whenSomethingFailsAfterTheBankDecidedThenARetryNeverReachesTheBankAgain() {
    payments.failOnAdd = true;
    assertThatThrownBy(() -> service.processPayment(validRequest(), "key-1"))
        .isInstanceOf(IllegalStateException.class);

    payments.failOnAdd = false;
    assertThat(service.processPayment(validRequest(), "key-1")).isEqualTo(new KeyInUse());
    assertThat(bank.calls()).isEqualTo(1);
  }
}
