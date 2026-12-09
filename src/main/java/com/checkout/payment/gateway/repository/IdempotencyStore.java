package com.checkout.payment.gateway.repository;

import com.checkout.payment.gateway.exception.IdempotencyKeyInUseException;
import com.checkout.payment.gateway.exception.IdempotencyKeyMismatchException;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Repository;

/**
 * Remembers which Idempotency Key produced which Payment. A key is claimed before the Acquiring
 * Bank is called, then either completed with the Payment's id or released so it can be used again
 * (see docs/adr/0002).
 */
@Repository
public class IdempotencyStore {

  // paymentId is null while the request holding the key is still being processed.
  private record Entry(String fingerprint, UUID paymentId) {
  }

  private final Map<String, Entry> entries = new ConcurrentHashMap<>();

  /**
   * Claims {@code key} for a request with the given fingerprint.
   *
   * @return empty if the caller now holds the key and should process the request, or the id of
   *     the Payment the key already produced, which the caller should Replay
   * @throws IdempotencyKeyMismatchException if the key was used for a different request
   * @throws IdempotencyKeyInUseException if another request holding the key is still in progress
   */
  public Optional<UUID> claim(String key, String fingerprint) {
    Entry existing = entries.putIfAbsent(key, new Entry(fingerprint, null));
    if (existing == null) {
      return Optional.empty();
    }
    if (!existing.fingerprint().equals(fingerprint)) {
      throw new IdempotencyKeyMismatchException(key);
    }
    if (existing.paymentId() == null) {
      throw new IdempotencyKeyInUseException(key);
    }
    return Optional.of(existing.paymentId());
  }

  public void complete(String key, UUID paymentId) {
    entries.computeIfPresent(key, (k, entry) -> new Entry(entry.fingerprint(), paymentId));
  }

  public void release(String key) {
    entries.remove(key);
  }
}
