package com.checkout.payment.gateway.exception;

import com.checkout.payment.gateway.model.ErrorResponse;
import com.checkout.payment.gateway.model.RejectedResponse;
import com.checkout.payment.gateway.model.ValidationError;
import com.checkout.payment.gateway.observability.PaymentMetrics;
import com.checkout.payment.gateway.observability.PaymentMetrics.Outcome;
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

  @ExceptionHandler(PaymentRejectedException.class)
  public ResponseEntity<RejectedResponse> handleRejected(PaymentRejectedException ex) {
    LOG.info("Payment request rejected: {}", ex.getErrors());
    return new ResponseEntity<>(new RejectedResponse(ex.getErrors()), HttpStatus.BAD_REQUEST);
  }

  // Malformed JSON, wrong JSON types and out-of-range numbers are Rejected like any other invalid
  // input. The exception message is not echoed back because it can contain the submitted values.
  // These never reach the service, so they are counted here; the currency could not be read.
  @ExceptionHandler(HttpMessageNotReadableException.class)
  public ResponseEntity<RejectedResponse> handleUnreadable(HttpMessageNotReadableException ex) {
    ValidationError error = fieldOf(ex)
        .map(field -> new ValidationError(field, "has an invalid type or value"))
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

  @ExceptionHandler(IdempotencyKeyInUseException.class)
  public ResponseEntity<ErrorResponse> handleKeyInUse(IdempotencyKeyInUseException ex) {
    LOG.info(ex.getMessage());
    return new ResponseEntity<>(new ErrorResponse(
        "A request with this Idempotency-Key is still in progress, retry shortly"),
        HttpStatus.CONFLICT);
  }

  @ExceptionHandler(IdempotencyKeyMismatchException.class)
  public ResponseEntity<ErrorResponse> handleKeyMismatch(IdempotencyKeyMismatchException ex) {
    LOG.warn(ex.getMessage());
    return new ResponseEntity<>(new ErrorResponse(
        "This Idempotency-Key was already used for a different request"),
        HttpStatus.UNPROCESSABLE_ENTITY);
  }

  @ExceptionHandler(AcquiringBankTimeoutException.class)
  public ResponseEntity<ErrorResponse> handleBankTimeout(AcquiringBankTimeoutException ex) {
    LOG.warn("Acquiring bank timed out", ex);
    return new ResponseEntity<>(new ErrorResponse("The acquiring bank did not respond in time"),
        HttpStatus.GATEWAY_TIMEOUT);
  }

  @ExceptionHandler(AcquiringBankException.class)
  public ResponseEntity<ErrorResponse> handleBankFailure(AcquiringBankException ex) {
    LOG.warn("Acquiring bank failed", ex);
    return new ResponseEntity<>(
        new ErrorResponse("The acquiring bank could not process the payment"),
        HttpStatus.BAD_GATEWAY);
  }

  private static Optional<String> fieldOf(HttpMessageNotReadableException ex) {
    if (ex.getCause() instanceof JsonMappingException mappingException
        && !mappingException.getPath().isEmpty()) {
      return Optional.ofNullable(mappingException.getPath().get(0).getFieldName());
    }
    return Optional.empty();
  }
}
