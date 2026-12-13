package com.checkout.payment.gateway.controller;

import com.checkout.payment.gateway.model.PaymentRequest;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Reads a Payment Request from its JSON body one field at a time. A field with the wrong JSON type
 * is noted and read as null instead of failing the whole body, so the Merchant hears about every
 * invalid field at once. Types are strict: "4" is not a month and 1.0 is not an amount.
 */
final class PaymentRequestReader {

  /** The request, with null for each field named in {@code invalidTypeFields}. */
  record Read(PaymentRequest request, Set<String> invalidTypeFields) {
  }

  private PaymentRequestReader() {
  }

  static Read read(ObjectNode body) {
    Set<String> invalid = new LinkedHashSet<>();
    PaymentRequest request = new PaymentRequest(
        field(body, "card_number", JsonNode::isTextual, JsonNode::textValue, invalid),
        field(body, "expiry_month", PaymentRequestReader::isInt, JsonNode::intValue, invalid),
        field(body, "expiry_year", PaymentRequestReader::isInt, JsonNode::intValue, invalid),
        field(body, "currency", JsonNode::isTextual, JsonNode::textValue, invalid),
        field(body, "amount", PaymentRequestReader::isLong, JsonNode::longValue, invalid),
        field(body, "cvv", JsonNode::isTextual, JsonNode::textValue, invalid));
    return new Read(request, invalid);
  }

  // A missing field and an explicit null are both left for the validator to report as required.
  private static <T> T field(ObjectNode body, String name, Predicate<JsonNode> hasType,
      Function<JsonNode, T> value, Set<String> invalid) {
    JsonNode node = body.get(name);
    if (node == null || node.isNull()) {
      return null;
    }
    if (!hasType.test(node)) {
      invalid.add(name);
      return null;
    }
    return value.apply(node);
  }

  private static boolean isInt(JsonNode node) {
    return node.isIntegralNumber() && node.canConvertToInt();
  }

  private static boolean isLong(JsonNode node) {
    return node.isIntegralNumber() && node.canConvertToLong();
  }
}
