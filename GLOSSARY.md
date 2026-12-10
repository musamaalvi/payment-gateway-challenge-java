# Payment Gateway

An API that lets a Merchant take card payments from Shoppers by validating payment requests and forwarding them to an Acquiring Bank for a decision.

## Parties

**Merchant**:
The business selling a product, and the only client of the Payment Gateway's API.
_Avoid_: Client, customer, seller

**Shopper**:
The person buying from a Merchant, whose card is being charged.
_Avoid_: Customer, cardholder, user

**Acquiring Bank**:
The third party that decides whether a Payment is authorized and moves the money from the Shopper's card to the Merchant.
_Avoid_: Bank simulator (that is only our stand-in for it), processor

## Payments

**Payment**:
A Merchant's request to charge a Shopper's card that the Acquiring Bank has decided on; it is always either Authorized or Declined.
_Avoid_: Transaction, charge, order

**Payment Request**:
What a Merchant submits to the gateway asking for a Payment; it becomes a Payment only if it is valid and the Acquiring Bank gives a decision.
_Avoid_: Payment (before a decision exists)

**Idempotency Key**:
A Merchant-chosen identifier for one intended Payment, so that sending the same Payment Request again never produces a second Payment.
_Avoid_: Request id, reference, dedup key

**Replay**:
The gateway's answer to a repeated Payment Request carrying an Idempotency Key it has already completed: the original Payment, returned without contacting the Acquiring Bank again.
_Avoid_: Retry (that is what the Merchant does), duplicate

## Payment outcomes

**Rejected**:
A Payment Request the gateway refused because it was invalid; the Acquiring Bank is never contacted and no Payment exists.
_Avoid_: Declined, invalid payment, failed

**No Decision**:
A Payment Request the Acquiring Bank was asked about but gave no Authorized or Declined answer, because it errored or did not reply in time; no Payment exists, and the bank may still have acted on it.
_Avoid_: Failed, error, bank failure

**Authorized**:
The Acquiring Bank approved the Payment.
_Avoid_: Approved, successful

**Declined**:
The Acquiring Bank refused the Payment.
_Avoid_: Failed, rejected, unauthorized
