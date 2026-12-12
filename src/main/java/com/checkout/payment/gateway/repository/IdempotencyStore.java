package com.checkout.payment.gateway.repository;

import java.util.Map;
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

  /** The answer to a claim. */
  public sealed interface Claim {

    /** The caller now holds the key and should process the request. */
    record Claimed() implements Claim {
    }

    /** The key already produced this Payment, which the caller should Replay. */
    record Completed(UUID paymentId) implements Claim {
    }

    /** Another request holding the key is still in progress. */
    record InProgress() implements Claim {
    }

    /** The key was used for a different request. A mismatch wins over in progress. */
    record Mismatch() implements Claim {
    }
  }

  /** Claims {@code key} for a request with the given fingerprint. */
  public Claim claim(String key, String fingerprint) {
    Entry existing = entries.putIfAbsent(key, new Entry(fingerprint, null));
    if (existing == null) {
      return new Claim.Claimed();
    }
    if (!existing.fingerprint().equals(fingerprint)) {
      return new Claim.Mismatch();
    }
    if (existing.paymentId() == null) {
      return new Claim.InProgress();
    }
    return new Claim.Completed(existing.paymentId());
  }

  public void complete(String key, UUID paymentId) {
    entries.computeIfPresent(key, (k, entry) -> new Entry(entry.fingerprint(), paymentId));
  }

  public void release(String key) {
    entries.remove(key);
  }
}
