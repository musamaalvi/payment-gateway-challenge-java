# An Idempotency Key is released when the Acquiring Bank gives no decision

When a Payment Request carrying an Idempotency Key ends in a bank failure (`502`) or timeout (`504`), the key is forgotten, so the Merchant's retry with the same key is sent to the bank again. The alternative, locking the key as "outcome unknown" until someone reconciles, guarantees no double charge but leaves the Merchant unable to take the payment at all. We chose recoverability.

## Consequences

- After a `504` the bank may already have charged the card, so a retry can still double-charge. Only bank-side idempotency (passing our own reference to the bank so it deduplicates) closes this; the bank simulator does not support it. This is the reconciliation gap already noted in [ADR 0001](0001-payment-exists-only-after-bank-decision.md).
- Rejected requests also release their key, so a Merchant can correct a request and resend it with the same key.
