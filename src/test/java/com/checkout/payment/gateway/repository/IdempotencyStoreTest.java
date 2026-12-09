package com.checkout.payment.gateway.repository;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.checkout.payment.gateway.exception.IdempotencyKeyInUseException;
import com.checkout.payment.gateway.exception.IdempotencyKeyMismatchException;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class IdempotencyStoreTest {

  private final IdempotencyStore store = new IdempotencyStore();

  @Test
  void whenKeyIsNewThenItIsClaimed() {
    assertThat(store.claim("key-1", "fingerprint-a")).isEmpty();
  }

  @Test
  void whenKeyIsCompletedThenClaimReturnsItsPayment() {
    UUID paymentId = UUID.randomUUID();
    store.claim("key-1", "fingerprint-a");
    store.complete("key-1", paymentId);

    assertThat(store.claim("key-1", "fingerprint-a")).contains(paymentId);
  }

  @Test
  void whenKeyIsStillInProgressThenClaimFails() {
    store.claim("key-1", "fingerprint-a");

    assertThatThrownBy(() -> store.claim("key-1", "fingerprint-a"))
        .isInstanceOf(IdempotencyKeyInUseException.class);
  }

  @Test
  void whenKeyIsReusedForADifferentRequestThenClaimFails() {
    store.claim("key-1", "fingerprint-a");
    store.complete("key-1", UUID.randomUUID());

    assertThatThrownBy(() -> store.claim("key-1", "fingerprint-b"))
        .isInstanceOf(IdempotencyKeyMismatchException.class);
  }

  @Test
  void whenKeyIsReusedForADifferentRequestWhileInProgressThenMismatchWins() {
    store.claim("key-1", "fingerprint-a");

    assertThatThrownBy(() -> store.claim("key-1", "fingerprint-b"))
        .isInstanceOf(IdempotencyKeyMismatchException.class);
  }

  @Test
  void whenKeyIsReleasedThenItCanBeClaimedAgainForAnyRequest() {
    store.claim("key-1", "fingerprint-a");
    store.release("key-1");

    assertThat(store.claim("key-1", "fingerprint-b")).isEmpty();
  }

  @Test
  void whenKeysDifferThenTheyAreIndependent() {
    store.claim("key-1", "fingerprint-a");

    assertThat(store.claim("key-2", "fingerprint-a")).isEmpty();
  }
}
