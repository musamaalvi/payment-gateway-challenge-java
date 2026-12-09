# A Payment exists only once the Acquiring Bank has decided

A Payment is stored, and given an id the Merchant can retrieve, only when the Acquiring Bank returns a decision (Authorized or Declined). A Rejected Payment Request (invalid input) is answered with `400` and never stored; a bank failure (error, unreadable response) is answered with `502`, or `504` on timeout, and is also not stored. This keeps the retrievable statuses to exactly the two the spec allows and avoids inventing a "Failed" or "Unknown" status.

## Consequences

- There is no audit trail of rejected or failed attempts; only logs record them.
- On a bank timeout or dropped connection the bank may have authorized the charge without us knowing. A production system would need a reconciliation process against the bank, plus merchant idempotency keys so retries are safe. Both are out of scope here.
