package com.checkout.payment.gateway.client;

import com.checkout.payment.gateway.model.PaymentRequest;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * In-memory Acquiring Bank for tests: returns whatever outcome it was told to, and counts calls.
 */
public class FakeAcquiringBank implements AcquiringBank {

  private volatile BankOutcome next = new BankOutcome.Decided(true, "auth-1");
  private final AtomicInteger calls = new AtomicInteger();

  public void willReturn(BankOutcome outcome) {
    next = outcome;
  }

  public int calls() {
    return calls.get();
  }

  @Override
  public BankOutcome authorize(PaymentRequest request) {
    calls.incrementAndGet();
    return next;
  }
}
