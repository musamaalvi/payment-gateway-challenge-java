package com.checkout.payment.gateway.service;

import static org.assertj.core.api.Assertions.assertThat;

import com.checkout.payment.gateway.model.PaymentRequest;
import com.checkout.payment.gateway.model.ValidationError;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;

class PaymentRequestValidatorTest {

  // "Today" is 7 December 2026, so 12/2026 is the earliest and 12/2036 the latest valid expiry.
  private static final Clock CLOCK = Clock.fixed(Instant.parse("2026-12-07T10:00:00Z"),
      ZoneOffset.UTC);

  private final PaymentRequestValidator validator = new PaymentRequestValidator(CLOCK, 10);

  private static PaymentRequest request(String cardNumber, Integer month, Integer year,
      String currency, Long amount, String cvv) {
    return new PaymentRequest(cardNumber, month, year, currency, amount, cvv);
  }

  private static PaymentRequest validRequest() {
    return request("2222405343248877", 4, 2027, "GBP", 100L, "123");
  }

  @Test
  void whenRequestIsValidThenNoErrors() {
    assertThat(validator.validate(validRequest())).isEmpty();
  }

  @Test
  void whenEveryFieldIsMissingThenEachIsReported() {
    List<ValidationError> errors = validator.validate(
        request(null, null, null, null, null, null));

    assertThat(errors).extracting(ValidationError::field).containsExactly(
        "card_number", "expiry_month", "expiry_year", "currency", "amount", "cvv");
    assertThat(errors).extracting(ValidationError::message).containsOnly("is required");
  }

  @Test
  void whenSeveralFieldsAreInvalidThenAllAreReported() {
    List<ValidationError> errors = validator.validate(
        request("123", 13, 2027, "JPY", 0L, "12"));

    assertThat(errors).extracting(ValidationError::field).containsExactly(
        "card_number", "expiry_month", "currency", "amount", "cvv");
  }

  @Test
  void whenFieldsHadTheWrongJsonTypeThenTheyAreReportedInOrderWithTheOtherErrors() {
    // A field with the wrong JSON type arrives as null; it is reported as invalid, not missing.
    List<ValidationError> errors = validator.validate(
        request("2222405343248877", null, 2027, "GBP", null, "12"),
        Set.of("expiry_month", "amount"));

    assertThat(errors).containsExactly(
        new ValidationError("expiry_month", "has an invalid type or value"),
        new ValidationError("amount", "has an invalid type or value"),
        new ValidationError("cvv", "must be 3 or 4 digits"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"22224053432488", "2222405343248877123"})
  void whenCardNumberIs14To19DigitsThenItIsValid(String cardNumber) {
    assertThat(validator.validate(request(cardNumber, 4, 2027, "GBP", 100L, "123"))).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(strings = {"2222405343248", "22224053432488771234", "2222 4053 4324 8877",
      "222240534324887a", ""})
  void whenCardNumberIsNot14To19DigitsThenItIsRejected(String cardNumber) {
    assertThat(validator.validate(request(cardNumber, 4, 2027, "GBP", 100L, "123")))
        .containsExactly(new ValidationError("card_number", "must be 14 to 19 digits"));
  }

  @ParameterizedTest
  @ValueSource(ints = {0, 13, -1})
  void whenExpiryMonthIsOutOfRangeThenItIsRejected(int month) {
    assertThat(validator.validate(request("2222405343248877", month, 2027, "GBP", 100L, "123")))
        .containsExactly(new ValidationError("expiry_month", "must be between 1 and 12"));
  }

  @ParameterizedTest
  @CsvSource({"1, 2027", "12, 2027", "12, 2026", "12, 2036"})
  void whenExpiryIsBetweenThisMonthAndTenYearsAheadThenItIsValid(int month, int year) {
    assertThat(validator.validate(request("2222405343248877", month, year, "GBP", 100L, "123")))
        .isEmpty();
  }

  @ParameterizedTest
  @CsvSource({"11, 2026", "12, 2025", "12, 26"})
  void whenExpiryIsBeforeThisMonthThenItIsRejected(int month, int year) {
    assertThat(validator.validate(request("2222405343248877", month, year, "GBP", 100L, "123")))
        .containsExactly(new ValidationError("expiry_date", "card has expired"));
  }

  @ParameterizedTest
  @CsvSource({"1, 2037", "12, 2037", "1, " + Integer.MAX_VALUE})
  void whenExpiryIsMoreThanTenYearsAheadThenItIsRejected(int month, int year) {
    assertThat(validator.validate(request("2222405343248877", month, year, "GBP", 100L, "123")))
        .containsExactly(new ValidationError("expiry_date", "must be within 10 years"));
  }

  @Test
  void whenMaxExpiryYearsIsConfiguredThenThatLimitApplies() {
    PaymentRequestValidator twoYears = new PaymentRequestValidator(CLOCK, 2);

    assertThat(twoYears.validate(request("2222405343248877", 12, 2028, "GBP", 100L, "123")))
        .isEmpty();
    assertThat(twoYears.validate(request("2222405343248877", 1, 2029, "GBP", 100L, "123")))
        .containsExactly(new ValidationError("expiry_date", "must be within 2 years"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"GBP", "USD", "EUR"})
  void whenCurrencyIsSupportedThenItIsValid(String currency) {
    assertThat(validator.validate(request("2222405343248877", 4, 2027, currency, 100L, "123")))
        .isEmpty();
  }

  @ParameterizedTest
  @ValueSource(strings = {"gbp", "Gbp", "JPY", "GB", "GBPP", " GBP", ""})
  void whenCurrencyIsNotExactlyASupportedCodeThenItIsRejected(String currency) {
    assertThat(validator.validate(request("2222405343248877", 4, 2027, currency, 100L, "123")))
        .containsExactly(new ValidationError("currency", "must be one of GBP, USD, EUR"));
  }

  @Test
  void whenAmountIsOneMinorUnitThenItIsValid() {
    assertThat(validator.validate(request("2222405343248877", 4, 2027, "GBP", 1L, "123")))
        .isEmpty();
  }

  @ParameterizedTest
  @ValueSource(longs = {0, -1, Long.MIN_VALUE})
  void whenAmountIsNotPositiveThenItIsRejected(long amount) {
    assertThat(validator.validate(request("2222405343248877", 4, 2027, "GBP", amount, "123")))
        .containsExactly(new ValidationError("amount", "must be greater than 0"));
  }

  @ParameterizedTest
  @ValueSource(strings = {"123", "1234", "012"})
  void whenCvvIs3Or4DigitsThenItIsValid(String cvv) {
    assertThat(validator.validate(request("2222405343248877", 4, 2027, "GBP", 100L, cvv)))
        .isEmpty();
  }

  @ParameterizedTest
  @ValueSource(strings = {"12", "12345", "12a", ""})
  void whenCvvIsNot3Or4DigitsThenItIsRejected(String cvv) {
    assertThat(validator.validate(request("2222405343248877", 4, 2027, "GBP", 100L, cvv)))
        .containsExactly(new ValidationError("cvv", "must be 3 or 4 digits"));
  }

  @Test
  void whenIdempotencyKeyIsAbsentThenItIsValid() {
    assertThat(validator.validateIdempotencyKey(null)).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(strings = {"a", "order-1", "3f1c2b9e-6a1d-4c55-9f0e-2a7b8c9d0e1f", "key with spaces"})
  void whenIdempotencyKeyIsPrintableAndShortEnoughThenItIsValid(String key) {
    assertThat(validator.validateIdempotencyKey(key)).isEmpty();
  }

  @Test
  void whenIdempotencyKeyIs255CharactersThenItIsValid() {
    assertThat(validator.validateIdempotencyKey("k".repeat(255))).isEmpty();
  }

  @ParameterizedTest
  @ValueSource(strings = {"", "tab\tkey", "new\nline", "café"})
  void whenIdempotencyKeyIsEmptyOrNotPrintableThenItIsRejected(String key) {
    assertThat(validator.validateIdempotencyKey(key)).containsExactly(
        new ValidationError("Idempotency-Key", "must be 1 to 255 printable characters"));
  }

  @Test
  void whenIdempotencyKeyIs256CharactersThenItIsRejected() {
    assertThat(validator.validateIdempotencyKey("k".repeat(256))).containsExactly(
        new ValidationError("Idempotency-Key", "must be 1 to 255 printable characters"));
  }
}
