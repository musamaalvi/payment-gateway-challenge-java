package com.checkout.payment.gateway.exception;

import com.checkout.payment.gateway.model.ErrorResponse;
import com.checkout.payment.gateway.model.RejectedResponse;
import com.checkout.payment.gateway.model.ValidationError;
import com.checkout.payment.gateway.observability.PaymentMetrics;
import com.checkout.payment.gateway.observability.PaymentMetrics.Outcome;
import com.fasterxml.jackson.core.JsonParseException;
import com.fasterxml.jackson.databind.JsonMappingException;
import java.util.List;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ExceptionHandler;

@ControllerAdvice
public class CommonExceptionHandler {

  private static final Logger LOG = LoggerFactory.getLogger(CommonExceptionHandler.class);

  private final PaymentMetrics metrics;

  public CommonExceptionHandler(PaymentMetrics metrics) {
    this.metrics = metrics;
  }

  // Malformed JSON, wrong JSON types and out-of-range numbers are Rejected like any other invalid
  // input. The exception message is not echoed back because it can contain the submitted values.
  // These never reach the service, so they are counted here; the currency could not be read.
  @ExceptionHandler(HttpMessageNotReadableException.class)
  public ResponseEntity<RejectedResponse> handleUnreadable(HttpMessageNotReadableException ex) {
    ValidationError error = leadingZeroField(ex)
        .map(field -> new ValidationError(field,
            "must be a number without leading zeros, e.g. 4 not 04"))
        .or(() -> fieldOf(ex).map(field -> new ValidationError(field,
            "has an invalid type or value")))
        .orElse(new ValidationError("body", "must be a valid JSON object"));
    LOG.info("Payment request rejected: {}", error);
    metrics.paymentProcessed(Outcome.REJECTED, null);
    return new ResponseEntity<>(new RejectedResponse(List.of(error)), HttpStatus.BAD_REQUEST);
  }

  @ExceptionHandler(PaymentNotFoundException.class)
  public ResponseEntity<ErrorResponse> handleNotFound(PaymentNotFoundException ex) {
    LOG.debug(ex.getMessage());
    return new ResponseEntity<>(new ErrorResponse("Payment not found"), HttpStatus.NOT_FOUND);
  }

  private static Optional<String> fieldOf(HttpMessageNotReadableException ex) {
    if (ex.getCause() instanceof JsonMappingException mappingException
        && !mappingException.getPath().isEmpty()) {
      return Optional.ofNullable(mappingException.getPath().get(0).getFieldName());
    }
    return Optional.empty();
  }

  // JSON forbids leading zeros in numbers, so "expiry_month": 04 fails while parsing, before any
  // field is mapped. The parser still knows which field it was reading.
  private static Optional<String> leadingZeroField(HttpMessageNotReadableException ex) {
    if (ex.getCause() instanceof JsonParseException parseException
        && parseException.getOriginalMessage().contains("Leading zeroes not allowed")
        && parseException.getProcessor() != null) {
      return Optional.ofNullable(
          parseException.getProcessor().getParsingContext().getCurrentName());
    }
    return Optional.empty();
  }
}
