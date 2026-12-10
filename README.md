# Payment Gateway

A payment gateway API. A Merchant submits a card payment, the gateway validates it and asks the Acquiring Bank (here a simulator) to decide, then stores the result so the Merchant can retrieve it later. Domain terms are defined in [GLOSSARY.md](GLOSSARY.md).

## Running it

Requires JDK 17. Docker is only needed for the bank simulator.

```bash
./gradlew test             # all tests; the bank is stubbed with WireMock, no Docker needed
docker-compose up -d       # start the bank simulator on :8080
./gradlew bootRun          # start the gateway on :8090
```

Swagger UI: http://localhost:8090/swagger-ui/index.html

Try it against the simulator (the card number's last digit picks the outcome: odd → Authorized, even → Declined, 0 → bank error):

```bash
curl -i localhost:8090/payments -H 'Content-Type: application/json' -d '{
  "card_number": "2222405343248877", "expiry_month": 4, "expiry_year": 2027,
  "currency": "GBP", "amount": 1050, "cvv": "123"}'
curl -i localhost:8090/payments/<id>
```

## API

| Request | Outcome | Response |
|---|---|---|
| `POST /payments` | Bank authorizes | `201`, `Location: /payments/{id}`, payment with `"status": "Authorized"` |
| `POST /payments` | Bank declines | `201`, `Location: /payments/{id}`, payment with `"status": "Declined"` |
| `POST /payments` | Request invalid | `400 {"status": "Rejected", "errors": [{"field", "message"}, …]}` |
| `POST /payments` | Bank errors or replies with no decision | `502 {"message"}` |
| `POST /payments` | Bank does not answer in time | `504 {"message"}` |
| `GET /payments/{id}` | Found | `200`, payment |
| `GET /payments/{id}` | Unknown or malformed id | `404 {"message": "Payment not found"}` |

A payment is `id`, `status`, `card_number_last_four`, `expiry_month`, `expiry_year`, `currency`, `amount`. All JSON is snake_case.

### Safe retries with `Idempotency-Key`

`POST /payments` accepts an optional `Idempotency-Key` header (1–255 printable characters), the Merchant's identifier for one intended payment. If the Merchant never saw our answer, for example their connection dropped or they got a `502`/`504`, they resend the same request with the same key. That can never produce a second Payment.

| Situation | Response | Bank called? |
|---|---|---|
| No key | As above: every request is a new Payment | Yes |
| Key already completed, same request | The original `201`, body and `Location`, plus `Idempotent-Replayed: true` | No |
| Key already used for a different request | `422 {"message"}` | No |
| Key still in progress (a concurrent retry) | `409 {"message"}`: retry shortly | No |
| Request Rejected, or bank fails (`502`/`504`) | As above, and the key is released so a retry is processed afresh | Rejected: no. Bank failure: yes |

A replayed Declined payment stays Declined. To genuinely try again, use a new key. "Same request" compares the six payment fields, so a retry that differs only in JSON whitespace or field order still matches. See [ADR 0002](docs/adr/0002-idempotency-key-released-on-bank-failure.md) for why the key is released after a bank failure.

## Design decisions

- **A Payment exists only once the bank has decided.** Rejected requests and bank failures are not stored and get no id, so the only retrievable statuses are the two the spec lists. See [ADR 0001](docs/adr/0001-payment-exists-only-after-bank-decision.md).
- **Rejected is a `400` that lists every problem**, not just the first, so a Merchant can fix a request in one go. The bank is never called.
- **Bank failures are `502`, timeouts `504`, never `503`.** A `503` would tell the Merchant the *gateway* is down. Only `authorized: true/false` from the bank counts as a decision; anything else (error status, unreadable body, missing field) is a `502`. A bank `400` is logged as an error because it means our validation let something through.
- **Validation is strict:**
  - Card number: string of 14–19 digits. CVV: string of 3–4 digits. Strings, because card numbers can exceed a `long` and CVVs can start with `0`.
  - Expiry month: 1–12. Expiry month/year must be no earlier than the current month (a card is valid until the end of its expiry month) and no later than 10 years ahead. The limit is set by `payment.validation.max-expiry-years`; the clock is UTC.
  - Currency: exactly `GBP`, `USD` or `EUR`. Lowercase is rejected rather than normalised.
  - Amount: integer in minor units, greater than 0, held as a `long` (an `int` would cap a GBP payment at about £21m).
  - JSON types must match: a numeric `card_number`, a string `expiry_month` or a decimal `amount` is Rejected rather than silently converted. Unknown extra fields are ignored.
- **Card data is minimised.** The full card number and CVV are never stored, returned or logged; only the last four digits are kept. The bank's authorization code is stored but not returned, as the spec does not list it.
- **Validation lives in one plain class** (`PaymentRequestValidator`) rather than Bean Validation annotations, so every rule is in one place, all errors are collected, and the clock and limit are injected for testing.
- **Storage is the in-memory repository** the template provides, made thread-safe with a `ConcurrentHashMap`.
- **Idempotency is kept in the service, not an HTTP filter.** An `IdempotencyStore` maps each key to a request fingerprint and, once done, the Payment's id. Claiming a key is one atomic `putIfAbsent`, so two concurrent requests cannot both reach the bank. A replay is rebuilt from the stored Payment, so no response bodies are cached. The fingerprint is a SHA-256 hash of the parsed fields, so the card number and CVV are not stored in readable form.

## Assumptions

- No Luhn check on card numbers. The spec does not ask for one, and the simulator's test cards only depend on the last digit.
- A two-digit expiry year such as `26` is taken literally (year 26, so expired), not guessed to mean 2026.
- No upper limit on amount beyond what a `long` holds; the spec gives none.

## Out of scope (what production would need next)

- **Bank-side idempotency and reconciliation.** After a bank timeout the bank may have authorized the charge without us knowing, and a retry with the same key is sent to the bank again. Passing our own reference to the bank so it deduplicates would close this; the simulator does not support it.
- **Idempotency key lifecycle.** Keys never expire (real systems keep them for about 24 hours), are global rather than per Merchant, and are lost on restart along with the in-memory store. In production the fingerprint should be a keyed HMAC rather than a plain SHA-256: card numbers have little entropy, so an unkeyed hash of one could be brute-forced.
- **Merchant authentication.** Anyone with a payment id can currently read that payment; payments should be scoped to the Merchant that created them.
- **Real storage**, retries and rate limiting.
- **Observability beyond the slice below**: JSON logs (`logstash-logback-encoder` on Boot 3.1), distributed tracing (Micrometer Tracing with OpenTelemetry, passing `traceparent` to the bank), a log filter that masks any 13–19 digit run as a safety net for card numbers, and dashboards and alerts.

## Observability

Actuator runs on a **separate port, 8091**, so it can be firewalled off from the network Merchants reach. Exposed endpoints: `health` (with `liveness` and `readiness`), `info`, `metrics` and `prometheus`.

```bash
curl localhost:8091/actuator/health/readiness
curl localhost:8091/actuator/prometheus | grep -E '^(payments|acquiring_bank|idempotency)'
```

**Metrics** (every tag value comes from a fixed set, so Merchant input can never create new series):

| Metric | Tags | Tells you |
|---|---|---|
| `payments.processed` | `outcome` = `authorized`, `declined`, `rejected`, `no_decision_error`, `no_decision_timeout`; `currency` = `GBP`, `USD`, `EUR` or `invalid` | Authorization and decline rates. Each Payment Request is counted once, so replays, `409`s and `422`s are not counted. |
| `acquiring_bank.requests` (timer, with histogram buckets for p95/p99) | `result` = `authorized`, `declined`, `http_4xx`, `http_5xx`, `timeout`, `unreachable`, `unreadable` | Whether the bank is slow or failing, separately from us |
| `idempotency.claims` | `result` = `new`, `replayed`, `in_progress`, `mismatch` | Merchant retry behaviour; many `mismatch` results point to a Merchant bug |

**Logs** carry `[request_id payment_id idempotency_key]` on every line. The request id is the Merchant's `X-Request-Id` when it is valid (1–128 printable characters), otherwise a generated UUID. Either way it is returned in the `X-Request-Id` response header, so a support conversation can start from the Merchant's own logs.

**There is no bank health check, on purpose.** The bank only offers `POST /payments`, so a probe would mean sending it payment requests every few seconds. Liveness and readiness depend only on the gateway itself, so a bank outage can never make an orchestrator restart or drain gateway instances: it shows up in `acquiring_bank.requests` instead.

Alerts worth adding: bank `http_5xx` + `timeout` over 5% for 5 minutes; bank p99 latency over 5s (half the read timeout); decline rate at double its normal level; any bank `http_4xx` (it means our validation let something through).

## Project layout

```
src/main/java/com/checkout/payment/gateway/
  controller/      HTTP endpoints
  service/         payment flow and request validation
  client/          Acquiring Bank HTTP client
  repository/      in-memory payment store
  model/           request, response and Payment records
  exception/       exceptions and their HTTP mapping
  configuration/   RestTemplate, Clock, Jackson and bank properties
  observability/   metrics, request id filter and log fields
```

---

# Instructions for candidates

This is the Java version of the Payment Gateway challenge. If you haven't already read this [README.md](https://github.com/cko-recruitment/) on the details of this exercise, please do so now.

## Requirements
- JDK 17
- Docker

## Template structure

src/ - A skeleton SpringBoot Application

test/ - Some simple JUnit tests

imposters/ - contains the bank simulator configuration. Don't change this

.editorconfig - don't change this. It ensures a consistent set of rules for submissions when reformatting code

docker-compose.yml - configures the bank simulator


## API Documentation
For documentation openAPI is included, and it can be found under the following url: **http://localhost:8090/swagger-ui/index.html**

**Feel free to change the structure of the solution, use a different library etc.**
