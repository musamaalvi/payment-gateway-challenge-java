package com.checkout.payment.gateway.controller;

import com.checkout.payment.gateway.client.BankOutcome.Reason;
import com.checkout.payment.gateway.exception.PaymentNotFoundException;
import com.checkout.payment.gateway.model.ErrorResponse;
import com.checkout.payment.gateway.model.Payment;
import com.checkout.payment.gateway.model.PaymentRequest;
import com.checkout.payment.gateway.model.PaymentResponse;
import com.checkout.payment.gateway.model.RejectedResponse;
import com.checkout.payment.gateway.service.PaymentGatewayService;
import com.checkout.payment.gateway.service.PaymentRequestResult;
import com.checkout.payment.gateway.service.PaymentRequestResult.Created;
import com.checkout.payment.gateway.service.PaymentRequestResult.KeyInUse;
import com.checkout.payment.gateway.service.PaymentRequestResult.KeyMismatch;
import com.checkout.payment.gateway.service.PaymentRequestResult.NoDecision;
import com.checkout.payment.gateway.service.PaymentRequestResult.Rejected;
import com.checkout.payment.gateway.service.PaymentRequestResult.Replayed;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.responses.ApiResponses;
import java.net.URI;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/payments")
public class PaymentGatewayController {

  public static final String IDEMPOTENCY_KEY_HEADER = "Idempotency-Key";
  public static final String IDEMPOTENT_REPLAYED_HEADER = "Idempotent-Replayed";

  private final PaymentGatewayService paymentGatewayService;

  public PaymentGatewayController(PaymentGatewayService paymentGatewayService) {
    this.paymentGatewayService = paymentGatewayService;
  }

  @PostMapping
  @ApiResponses({
      @ApiResponse(responseCode = "201", description = "Authorized or Declined, or a Replay",
          content = @Content(schema = @Schema(implementation = PaymentResponse.class))),
      @ApiResponse(responseCode = "400", description = "Rejected",
          content = @Content(schema = @Schema(implementation = RejectedResponse.class))),
      @ApiResponse(responseCode = "409", description = "Idempotency-Key still in progress",
          content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
      @ApiResponse(responseCode = "422", description = "Idempotency-Key used for another request",
          content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
      @ApiResponse(responseCode = "502", description = "No Decision: the bank failed",
          content = @Content(schema = @Schema(implementation = ErrorResponse.class))),
      @ApiResponse(responseCode = "504", description = "No Decision: the bank timed out",
          content = @Content(schema = @Schema(implementation = ErrorResponse.class)))})
  public ResponseEntity<?> processPayment(
      @io.swagger.v3.oas.annotations.parameters.RequestBody(content = @Content(
          mediaType = "application/json",
          schema = @Schema(implementation = PaymentRequest.class)))
      @RequestBody ObjectNode body,
      @RequestHeader(value = IDEMPOTENCY_KEY_HEADER, required = false) String idempotencyKey) {
    PaymentRequestReader.Read read = PaymentRequestReader.read(body);
    return toResponse(paymentGatewayService.processPayment(
        read.request(), read.invalidTypeFields(), idempotencyKey));
  }

  // The id is taken as a String so a malformed id is a 404 like any unknown id, not a 400.
  @GetMapping("/{id}")
  public ResponseEntity<PaymentResponse> getPaymentById(@PathVariable String id) {
    return ResponseEntity.ok(PaymentResponse.from(paymentGatewayService.getPaymentById(parse(id))));
  }

  // The one place a Payment Request's outcome becomes an HTTP response.
  private static ResponseEntity<?> toResponse(PaymentRequestResult result) {
    if (result instanceof Created created) {
      return created(created.payment(), false);
    }
    if (result instanceof Replayed replayed) {
      return created(replayed.payment(), true);
    }
    if (result instanceof Rejected rejected) {
      return ResponseEntity.badRequest().body(new RejectedResponse(rejected.errors()));
    }
    if (result instanceof NoDecision noDecision) {
      return noDecision.reason() == Reason.TIMEOUT
          ? error(HttpStatus.GATEWAY_TIMEOUT, "The acquiring bank did not respond in time")
          : error(HttpStatus.BAD_GATEWAY, "The acquiring bank could not process the payment");
    }
    if (result instanceof KeyInUse) {
      return error(HttpStatus.CONFLICT,
          "A request with this Idempotency-Key is still in progress, retry shortly");
    }
    if (result instanceof KeyMismatch) {
      return error(HttpStatus.UNPROCESSABLE_ENTITY,
          "This Idempotency-Key was already used for a different request");
    }
    // Unreachable while PaymentRequestResult is sealed: Java 17 cannot check this exhaustively.
    throw new IllegalStateException("Unhandled payment request result: " + result);
  }

  private static ResponseEntity<PaymentResponse> created(Payment payment, boolean replayed) {
    ResponseEntity.BodyBuilder response =
        ResponseEntity.created(URI.create("/payments/" + payment.id()));
    if (replayed) {
      response.header(IDEMPOTENT_REPLAYED_HEADER, "true");
    }
    return response.body(PaymentResponse.from(payment));
  }

  private static ResponseEntity<ErrorResponse> error(HttpStatus status, String message) {
    return ResponseEntity.status(status).body(new ErrorResponse(message));
  }

  private static UUID parse(String id) {
    try {
      return UUID.fromString(id);
    } catch (IllegalArgumentException e) {
      throw new PaymentNotFoundException(id);
    }
  }
}
