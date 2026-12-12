package com.checkout.payment.gateway.client;

/**
 * What the Acquiring Bank said about a Payment Request: a decision, or No Decision.
 */
public sealed interface BankOutcome {

  /** The bank decided: Authorized or Declined. */
  record Decided(boolean authorized, String authorizationCode) implements BankOutcome {
  }

  /**
   * The bank gave no Authorized or Declined answer. After a {@link Reason#TIMEOUT} it may still
   * have acted on the request (see docs/adr/0002).
   */
  record NoDecision(Reason reason) implements BankOutcome {
  }

  enum Reason {
    /** The bank returned an error or a response with no decision in it. */
    ERROR,
    /** The bank did not answer in time. */
    TIMEOUT
  }
}
