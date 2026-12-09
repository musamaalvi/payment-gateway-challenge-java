package com.checkout.payment.gateway.service;

import com.checkout.payment.gateway.client.AcquiringBankClient;
import com.checkout.payment.gateway.client.BankDecision;
import com.checkout.payment.gateway.enums.PaymentStatus;
import com.checkout.payment.gateway.exception.PaymentNotFoundException;
import com.checkout.payment.gateway.exception.PaymentRejectedException;
import com.checkout.payment.gateway.model.Payment;
import com.checkout.payment.gateway.model.PaymentRequest;
import com.checkout.payment.gateway.model.ValidationError;
import com.checkout.payment.gateway.repository.IdempotencyStore;
import com.checkout.payment.gateway.repository.PaymentsRepository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

@Service
public class PaymentGatewayService {

  private static final Logger LOG = LoggerFactory.getLogger(PaymentGatewayService.class);

  private final PaymentsRepository paymentsRepository;
  private final IdempotencyStore idempotencyStore;
  private final PaymentRequestValidator validator;
  private final AcquiringBankClient bankClient;

  public PaymentGatewayService(PaymentsRepository paymentsRepository,
      IdempotencyStore idempotencyStore, PaymentRequestValidator validator,
      AcquiringBankClient bankClient) {
    this.paymentsRepository = paymentsRepository;
    this.idempotencyStore = idempotencyStore;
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
   *
   * <p>With an Idempotency Key, a request already completed under that key is Replayed without
   * calling the bank. The key is released if the request is Rejected or the bank gives no
   * decision, so the Merchant can retry with it (see docs/adr/0002).
   *
   * @param idempotencyKey the Merchant's Idempotency Key, or null if none was sent
   */
  public ProcessedPayment processPayment(PaymentRequest request, String idempotencyKey) {
    List<ValidationError> errors = new ArrayList<>(validator.validate(request));
    errors.addAll(validator.validateIdempotencyKey(idempotencyKey));
    if (!errors.isEmpty()) {
      throw new PaymentRejectedException(errors);
    }

    if (idempotencyKey == null) {
      return new ProcessedPayment(authorizeAndStore(request), false);
    }

    Optional<UUID> earlierPayment = idempotencyStore.claim(idempotencyKey, fingerprint(request));
    if (earlierPayment.isPresent()) {
      LOG.info("Replaying payment {} for idempotency key {}", earlierPayment.get(),
          idempotencyKey);
      return new ProcessedPayment(getPaymentById(earlierPayment.get()), true);
    }

    try {
      Payment payment = authorizeAndStore(request);
      idempotencyStore.complete(idempotencyKey, payment.id());
      return new ProcessedPayment(payment, false);
    } catch (RuntimeException e) {
      idempotencyStore.release(idempotencyKey);
      throw e;
    }
  }

  private Payment authorizeAndStore(PaymentRequest request) {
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

  // Hashes the parsed fields, so retries that differ only in JSON whitespace or field order match.
  // The fields are already validated, so none can contain the separator.
  private static String fingerprint(PaymentRequest request) {
    String fields = String.join("|",
        request.cardNumber(),
        request.expiryMonth().toString(),
        request.expiryYear().toString(),
        request.currency(),
        request.amount().toString(),
        request.cvv());
    try {
      byte[] hash = MessageDigest.getInstance("SHA-256")
          .digest(fields.getBytes(StandardCharsets.UTF_8));
      return HexFormat.of().formatHex(hash);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 is not available", e);
    }
  }
}
