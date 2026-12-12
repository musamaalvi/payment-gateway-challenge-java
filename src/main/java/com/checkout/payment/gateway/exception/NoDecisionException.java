package com.checkout.payment.gateway.exception;

import com.checkout.payment.gateway.client.BankOutcome.Reason;

/**
 * A Payment Request ended in No Decision: nothing was stored, and the Merchant is told the bank
 * could not decide.
 */
public class NoDecisionException extends RuntimeException {

  private final Reason reason;

  public NoDecisionException(Reason reason) {
    super("Acquiring bank gave no decision: " + reason);
    this.reason = reason;
  }

  public Reason getReason() {
    return reason;
  }
}
