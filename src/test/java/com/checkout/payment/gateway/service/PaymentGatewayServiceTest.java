package com.checkout.payment.gateway.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.checkout.payment.gateway.client.BankOutcome.Decided;
import com.checkout.payment.gateway.client.BankOutcome.NoDecision;
import com.checkout.payment.gateway.client.BankOutcome.Reason;
import com.checkout.payment.gateway.client.FakeAcquiringBank;
import com.checkout.payment.gateway.enums.PaymentStatus;
import com.checkout.payment.gateway.exception.IdempotencyKeyInUseException;
import com.checkout.payment.gateway.exception.NoDecisionException;
import com.checkout.payment.gateway.model.Payment;
import com.checkout.payment.gateway.model.PaymentRequest;
import com.checkout.payment.gateway.observability.PaymentMetrics;
import com.checkout.payment.gateway.repository.IdempotencyStore;
import com.checkout.payment.gateway.repository.PaymentsRepository;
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
 * The payment flow against an in-memory Acquiring Bank: no Spring, no HTTP, no waiting.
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

  private double processed(String outcome) {
    var counter = registry.find(PaymentMetrics.PAYMENTS_PROCESSED).tag("outcome", outcome)
        .counter();
    return counter == null ? 0 : counter.count();
  }

  @Test
  void whenBankAuthorizesThenAnAuthorizedPaymentIsStored() {
    bank.willReturn(new Decided(true, "auth-1"));

    Payment payment = service.processPayment(validRequest(), null).payment();

    assertThat(payment.status()).isEqualTo(PaymentStatus.AUTHORIZED);
    assertThat(payment.cardNumberLastFour()).isEqualTo("8877");
    assertThat(payment.authorizationCode()).isEqualTo("auth-1");
    assertThat(payments.added).containsExactly(payment);
    assertThat(processed("authorized")).isEqualTo(1);
  }

  @Test
  void whenBankDeclinesThenADeclinedPaymentIsStored() {
    bank.willReturn(new Decided(false, ""));

    Payment payment = service.processPayment(validRequest(), null).payment();

    assertThat(payment.status()).isEqualTo(PaymentStatus.DECLINED);
    assertThat(payments.added).containsExactly(payment);
  }

  @ParameterizedTest
  @EnumSource(Reason.class)
  void whenBankGivesNoDecisionThenNothingIsStoredAndTheReasonIsReported(Reason reason) {
    bank.willReturn(new NoDecision(reason));

    assertThatThrownBy(() -> service.processPayment(validRequest(), null))
        .isInstanceOfSatisfying(NoDecisionException.class,
            e -> assertThat(e.getReason()).isEqualTo(reason));

    assertThat(payments.added).isEmpty();
    assertThat(processed("no_decision_" + reason.name().toLowerCase())).isEqualTo(1);
  }

  @Test
  void whenBankGaveNoDecisionThenARetryWithTheSameKeyReachesTheBankAgain() {
    bank.willReturn(new NoDecision(Reason.TIMEOUT));
    assertThatThrownBy(() -> service.processPayment(validRequest(), "key-1"))
        .isInstanceOf(NoDecisionException.class);

    bank.willReturn(new Decided(true, "auth-1"));
    ProcessedPayment retry = service.processPayment(validRequest(), "key-1");

    assertThat(retry.replayed()).isFalse();
    assertThat(retry.payment().status()).isEqualTo(PaymentStatus.AUTHORIZED);
    assertThat(bank.calls()).isEqualTo(2);
  }

  @Test
  void whenBankDecidedThenARetryWithTheSameKeyIsReplayedWithoutCallingTheBank() {
    Payment first = service.processPayment(validRequest(), "key-1").payment();

    ProcessedPayment retry = service.processPayment(validRequest(), "key-1");

    assertThat(retry.replayed()).isTrue();
    assertThat(retry.payment()).isEqualTo(first);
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
    assertThatThrownBy(() -> service.processPayment(validRequest(), "key-1"))
        .isInstanceOf(IdempotencyKeyInUseException.class);
    assertThat(bank.calls()).isEqualTo(1);
  }
}
