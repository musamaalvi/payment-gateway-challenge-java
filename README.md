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

## Assumptions

- No Luhn check on card numbers. The spec does not ask for one, and the simulator's test cards only depend on the last digit.
- A two-digit expiry year such as `26` is taken literally (year 26, so expired), not guessed to mean 2026.
- No upper limit on amount beyond what a `long` holds; the spec gives none.

## Out of scope (what production would need next)

- **Idempotency.** A Merchant retrying after a timeout could charge the Shopper twice. An `Idempotency-Key` header is the most important missing piece.
- **Reconciliation.** After a bank timeout the bank may have authorized the charge without us knowing.
- **Merchant authentication.** Anyone with a payment id can currently read that payment; payments should be scoped to the Merchant that created them.
- **Real storage**, retries, metrics and rate limiting.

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
