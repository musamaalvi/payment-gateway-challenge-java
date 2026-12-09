package com.checkout.payment.gateway.service;

import com.checkout.payment.gateway.client.AcquiringBankClient;
import com.checkout.payment.gateway.client.BankDecision;
import com.checkout.payment.gateway.enums.PaymentStatus;
import com.checkout.payment.gateway.exception.PaymentNotFoundException;
import com.checkout.payment.gateway.exception.PaymentRejectedException;
import com.checkout.payment.gateway.model.Payment;
import com.checkout.payment.gateway.model.PaymentRequest;
import com.checkout.payment.gateway.model.ValidationError;
import com.checkout.payment.gateway.repository.PaymentsRepository;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class PaymentGatewayService {

  private static final Logger LOG = LoggerFactory.getLogger(PaymentGatewayService.class);

  private final PaymentsRepository paymentsRepository;
  private final PaymentRequestValidator validator;
  private final AcquiringBankClient bankClient;

  public PaymentGatewayService(PaymentsRepository paymentsRepository,
      PaymentRequestValidator validator, AcquiringBankClient bankClient) {
    this.paymentsRepository = paymentsRepository;
    this.validator = validator;
    this.bankClient = bankClient;
  }

  public Payment getPaymentById(UUID id) {
    LOG.debug("Requesting access to payment with ID {}", id);
    return paymentsRepository.get(id)
        .orElseThrow(() -> new PaymentNotFoundException(id.toString()));
  }

  /**
   * Validates the request, asks the Acquiring Bank for a decision and stores the resulting
   * Payment. Nothing is stored if the request is Rejected or the bank gives no decision (see
   * docs/adr/0001).
   */
  public Payment processPayment(PaymentRequest request) {
    List<ValidationError> errors = validator.validate(request);
    if (!errors.isEmpty()) {
      throw new PaymentRejectedException(errors);
    }

    BankDecision decision = bankClient.authorize(request);

    String cardNumber = request.cardNumber();
    Payment payment = new Payment(
        UUID.randomUUID(),
        decision.authorized() ? PaymentStatus.AUTHORIZED : PaymentStatus.DECLINED,
        cardNumber.substring(cardNumber.length() - 4),
        request.expiryMonth(),
        request.expiryYear(),
        request.currency(),
        request.amount(),
        decision.authorizationCode());
    paymentsRepository.add(payment);

    LOG.info("Payment {} {}", payment.id(), payment.status());
    return payment;
  }
}
