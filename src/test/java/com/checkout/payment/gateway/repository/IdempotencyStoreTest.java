package com.checkout.payment.gateway.repository;

import static org.assertj.core.api.Assertions.assertThat;

import com.checkout.payment.gateway.repository.IdempotencyStore.Claim;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class IdempotencyStoreTest {

  private final IdempotencyStore store = new IdempotencyStore();

  @Test
  void whenKeyIsNewThenItIsClaimed() {
    assertThat(store.claim("key-1", "fingerprint-a")).isEqualTo(new Claim.Claimed());
  }

  @Test
  void whenKeyIsCompletedThenClaimReturnsItsPayment() {
    UUID paymentId = UUID.randomUUID();
    store.claim("key-1", "fingerprint-a");
    store.complete("key-1", paymentId);

    assertThat(store.claim("key-1", "fingerprint-a")).isEqualTo(new Claim.Completed(paymentId));
  }

  @Test
  void whenKeyIsStillInProgressThenClaimSaysSo() {
    store.claim("key-1", "fingerprint-a");

    assertThat(store.claim("key-1", "fingerprint-a")).isEqualTo(new Claim.InProgress());
  }

  @Test
  void whenKeyIsReusedForADifferentRequestThenClaimIsAMismatch() {
    store.claim("key-1", "fingerprint-a");
    store.complete("key-1", UUID.randomUUID());

    assertThat(store.claim("key-1", "fingerprint-b")).isEqualTo(new Claim.Mismatch());
  }

  @Test
  void whenKeyIsReusedForADifferentRequestWhileInProgressThenMismatchWins() {
    store.claim("key-1", "fingerprint-a");

    assertThat(store.claim("key-1", "fingerprint-b")).isEqualTo(new Claim.Mismatch());
  }

  @Test
  void whenKeyIsReleasedThenItCanBeClaimedAgainForAnyRequest() {
    store.claim("key-1", "fingerprint-a");
    store.release("key-1");

    assertThat(store.claim("key-1", "fingerprint-b")).isEqualTo(new Claim.Claimed());
  }

  @Test
  void whenKeysDifferThenTheyAreIndependent() {
    store.claim("key-1", "fingerprint-a");

    assertThat(store.claim("key-2", "fingerprint-a")).isEqualTo(new Claim.Claimed());
  }
}
