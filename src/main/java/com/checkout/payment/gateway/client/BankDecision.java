package com.checkout.payment.gateway.client;

/**
 * The Acquiring Bank's decision on a payment: authorized or not, plus its authorization code.
 */
public record BankDecision(boolean authorized, String authorizationCode) {
}
