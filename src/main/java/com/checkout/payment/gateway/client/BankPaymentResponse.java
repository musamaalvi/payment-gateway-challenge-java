package com.checkout.payment.gateway.client;

/**
 * The Acquiring Bank's answer. {@code authorized} is boxed so a missing value can be told apart
 * from {@code false}.
 */
record BankPaymentResponse(Boolean authorized, String authorizationCode) {
}
