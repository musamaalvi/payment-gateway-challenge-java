package com.checkout.payment.gateway.exception;

/**
 * The Acquiring Bank did not give a decision: it returned an error or a response we could not
 * read.
 */
public class AcquiringBankException extends RuntimeException {

  public AcquiringBankException(String message) {
    super(message);
  }

  public AcquiringBankException(String message, Throwable cause) {
    super(message, cause);
  }
}
