package com.checkout.payment.gateway.service;

import com.checkout.payment.gateway.model.PaymentRequest;
import com.checkout.payment.gateway.model.ValidationError;
import java.time.Clock;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Checks a Payment Request against every rule and reports all failures at once. An empty result
 * means the request may be sent to the Acquiring Bank.
 */
@Component
public class PaymentRequestValidator {

  private static final Pattern CARD_NUMBER = Pattern.compile("\\d{14,19}");
  private static final Pattern CVV = Pattern.compile("\\d{3,4}");
  private static final Set<String> CURRENCIES = Set.of("GBP", "USD", "EUR");
  private static final Pattern IDEMPOTENCY_KEY = Pattern.compile("\\p{Print}{1,255}");

  private final Clock clock;
  private final int maxExpiryYears;

  public PaymentRequestValidator(Clock clock,
      @Value("${payment.validation.max-expiry-years}") int maxExpiryYears) {
    this.clock = clock;
    this.maxExpiryYears = maxExpiryYears;
  }

  public List<ValidationError> validate(PaymentRequest request) {
    return validate(request, Set.of());
  }

  /**
   * As {@link #validate(PaymentRequest)}, for a request read from JSON where some fields had the
   * wrong JSON type. Those fields arrive as null and are reported as invalid rather than missing,
   * in order with every other error.
   *
   * @param invalidTypeFields JSON names of the fields that had the wrong type
   */
  public List<ValidationError> validate(PaymentRequest request, Set<String> invalidTypeFields) {
    List<ValidationError> errors = new ArrayList<>();
    Presence presence = new Presence(invalidTypeFields, errors);

    if (presence.check("card_number", request.cardNumber())
        && !CARD_NUMBER.matcher(request.cardNumber()).matches()) {
      errors.add(new ValidationError("card_number", "must be 14 to 19 digits"));
    }

    boolean monthValid = false;
    if (presence.check("expiry_month", request.expiryMonth())) {
      if (request.expiryMonth() < 1 || request.expiryMonth() > 12) {
        errors.add(new ValidationError("expiry_month", "must be between 1 and 12"));
      } else {
        monthValid = true;
      }
    }

    if (presence.check("expiry_year", request.expiryYear()) && monthValid) {
      validateExpiryDate(request.expiryMonth(), request.expiryYear(), errors);
    }

    if (presence.check("currency", request.currency())
        && !CURRENCIES.contains(request.currency())) {
      errors.add(new ValidationError("currency", "must be one of GBP, USD, EUR"));
    }

    if (presence.check("amount", request.amount()) && request.amount() <= 0) {
      errors.add(new ValidationError("amount", "must be greater than 0"));
    }

    if (presence.check("cvv", request.cvv()) && !CVV.matcher(request.cvv()).matches()) {
      errors.add(new ValidationError("cvv", "must be 3 or 4 digits"));
    }

    return errors;
  }

  /** Reports a field that had the wrong type or is missing; true if its rules should run. */
  private record Presence(Set<String> invalidTypeFields, List<ValidationError> errors) {
    boolean check(String field, Object value) {
      if (invalidTypeFields.contains(field)) {
        errors.add(new ValidationError(field, "has an invalid type or value"));
        return false;
      }
      if (value == null) {
        errors.add(new ValidationError(field, "is required"));
        return false;
      }
      return true;
    }
  }

  /**
   * Checks an Idempotency-Key header value. A missing key ({@code null}) is valid: the header is
   * optional.
   */
  public List<ValidationError> validateIdempotencyKey(String key) {
    if (key == null || IDEMPOTENCY_KEY.matcher(key).matches()) {
      return List.of();
    }
    return List.of(
        new ValidationError("Idempotency-Key", "must be 1 to 255 printable characters"));
  }

  // Months are compared as a running count (year * 12 + month) so any int year is safe, where
  // YearMonth.of would throw for years outside its range.
  private void validateExpiryDate(int month, int year, List<ValidationError> errors) {
    YearMonth now = YearMonth.now(clock);
    long current = monthIndex(now.getYear(), now.getMonthValue());
    long expiry = monthIndex(year, month);

    if (expiry < current) {
      errors.add(new ValidationError("expiry_date", "card has expired"));
    } else if (expiry > current + maxExpiryYears * 12L) {
      errors.add(new ValidationError("expiry_date",
          "must be within " + maxExpiryYears + " years"));
    }
  }

  private static long monthIndex(int year, int month) {
    return year * 12L + month;
  }
}
