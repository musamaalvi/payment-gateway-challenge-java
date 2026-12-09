package com.checkout.payment.gateway.exception;

/**
 * The Acquiring Bank did not answer in time. It may still have decided on the payment.
 */
public class AcquiringBankTimeoutException extends AcquiringBankException {

  public AcquiringBankTimeoutException(String message, Throwable cause) {
    super(message, cause);
  }
}
