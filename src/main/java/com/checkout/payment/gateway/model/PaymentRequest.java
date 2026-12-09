package com.checkout.payment.gateway.model;

/**
 * A Merchant's request for a Payment. Fields are boxed so a missing field arrives as null and is
 * reported by the validator rather than defaulting to zero.
 */
public record PaymentRequest(
    String cardNumber,
    Integer expiryMonth,
    Integer expiryYear,
    String currency,
    Long amount,
    String cvv) {

  // Never let the full card number or the CVV reach a log line.
  @Override
  public String toString() {
    return "PaymentRequest{" +
        "cardNumber='" + mask(cardNumber) + '\'' +
        ", expiryMonth=" + expiryMonth +
        ", expiryYear=" + expiryYear +
        ", currency='" + currency + '\'' +
        ", amount=" + amount +
        ", cvv='***'" +
        '}';
  }

  private static String mask(String cardNumber) {
    if (cardNumber == null || cardNumber.length() < 4) {
      return "****";
    }
    return "****" + cardNumber.substring(cardNumber.length() - 4);
  }
}
