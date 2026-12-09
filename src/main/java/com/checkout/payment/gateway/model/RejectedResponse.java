package com.checkout.payment.gateway.model;

import com.checkout.payment.gateway.enums.PaymentStatus;
import java.util.List;

public record RejectedResponse(PaymentStatus status, List<ValidationError> errors) {

  public RejectedResponse(List<ValidationError> errors) {
    this(PaymentStatus.REJECTED, errors);
  }
}
