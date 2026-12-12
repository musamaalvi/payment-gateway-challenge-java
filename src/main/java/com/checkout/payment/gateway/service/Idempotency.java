package com.checkout.payment.gateway.service;

import com.checkout.payment.gateway.model.Payment;
import com.checkout.payment.gateway.model.PaymentRequest;
import com.checkout.payment.gateway.observability.LogFields;
import com.checkout.payment.gateway.observability.PaymentMetrics;
import com.checkout.payment.gateway.observability.PaymentMetrics.ClaimResult;
import com.checkout.payment.gateway.repository.IdempotencyStore;
import com.checkout.payment.gateway.repository.IdempotencyStore.Claim;
import com.checkout.payment.gateway.repository.PaymentsRepository;
import com.checkout.payment.gateway.service.PaymentRequestResult.Created;
import com.checkout.payment.gateway.service.PaymentRequestResult.KeyInUse;
import com.checkout.payment.gateway.service.PaymentRequestResult.KeyMismatch;
import com.checkout.payment.gateway.service.PaymentRequestResult.Replayed;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.UUID;
import java.util.function.Supplier;
import org.slf4j.MDC;
import org.springframework.stereotype.Component;

/**
 * Runs a Payment Request under its Idempotency Key, so sending the same request again never
 * produces a second Payment. Owns the whole protocol: the request fingerprint, the atomic claim,
 * Replays, and when a key is completed or released (docs/adr/0002).
 */
@Component
public class Idempotency {

  private final IdempotencyStore store;
  private final PaymentsRepository payments;
  private final PaymentMetrics metrics;

  public Idempotency(IdempotencyStore store, PaymentsRepository payments, PaymentMetrics metrics) {
    this.store = store;
    this.payments = payments;
    this.metrics = metrics;
  }

  /**
   * Runs {@code attempt} at most once per key and request.
   *
   * <ul>
   *   <li>No key: runs the attempt.</li>
   *   <li>Key already completed for this request: Replays its Payment without running the
   *       attempt.</li>
   *   <li>Key in progress, or used for a different request: {@link KeyInUse} or
   *       {@link KeyMismatch}, without running the attempt.</li>
   *   <li>New key: runs the attempt. A {@link Created} result completes the key; any other result
   *       (No Decision) releases it so the Merchant can retry. If the attempt throws, the key stays
   *       claimed: the bank may already have decided, so a retry must not reach it again.</li>
   * </ul>
   *
   * @param key the Merchant's Idempotency Key, already validated, or null if none was sent
   * @param request the validated Payment Request the key is for
   */
  public PaymentRequestResult run(String key, PaymentRequest request,
      Supplier<PaymentRequestResult> attempt) {
    if (key == null) {
      return attempt.get();
    }

    MDC.put(LogFields.IDEMPOTENCY_KEY, key);
    Claim claim = store.claim(key, fingerprint(request));
    metrics.idempotencyClaim(claimResult(claim));

    if (claim instanceof Claim.Completed completed) {
      return new Replayed(replay(completed.paymentId()));
    }
    if (claim instanceof Claim.InProgress) {
      return new KeyInUse();
    }
    if (claim instanceof Claim.Mismatch) {
      return new KeyMismatch();
    }

    PaymentRequestResult result = attempt.get();
    if (result instanceof Created created) {
      store.complete(key, created.payment().id());
    } else {
      store.release(key);
    }
    return result;
  }

  private Payment replay(UUID paymentId) {
    Payment payment = payments.get(paymentId).orElseThrow(() -> new IllegalStateException(
        "Idempotency key completed with payment " + paymentId + ", which is not stored"));
    MDC.put(LogFields.PAYMENT_ID, payment.id().toString());
    return payment;
  }

  private static ClaimResult claimResult(Claim claim) {
    if (claim instanceof Claim.Completed) {
      return ClaimResult.REPLAYED;
    }
    if (claim instanceof Claim.InProgress) {
      return ClaimResult.IN_PROGRESS;
    }
    if (claim instanceof Claim.Mismatch) {
      return ClaimResult.MISMATCH;
    }
    return ClaimResult.NEW;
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
