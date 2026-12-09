package com.checkout.payment.gateway.client;

/**
 * The payment request in the Acquiring Bank's format. {@code expiryDate} is {@code MM/YYYY}.
 */
record BankPaymentRequest(
    String cardNumber,
    String expiryDate,
    String currency,
    long amount,
    String cvv) {

  @Override
  public String toString() {
    return "BankPaymentRequest{expiryDate='" + expiryDate + "', currency='" + currency
        + "', amount=" + amount + '}';
  }
}
