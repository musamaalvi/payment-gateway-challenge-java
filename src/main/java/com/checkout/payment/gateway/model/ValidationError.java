package com.checkout.payment.gateway.model;

/**
 * One reason a Payment Request was Rejected. {@code field} uses the JSON name the Merchant sent.
 */
public record ValidationError(String field, String message) {
}
