# Payment REST API (Milestone 4.6)

**Current Phase 8 contract:** [completion](../../docs/phase-8-completion.md) consolidates
fraud-gated payment execution, administrator review/audit APIs and safe customer lifecycle.
The additive [lifecycleStatus contract](../../docs/customer-payment-lifecycle.md) preserves
financial status, ownership and original idempotency/recovery. Approved review metadata
alone cannot execute a payment; V10 requires canonical audit-linked execution authority.
Async acceptance remains opt-in/disabled by default; funding remains synchronous.
The original Phase 4 and 6 checkpoint results below remain historical.

All endpoints require a valid bearer JWT. Actor UUIDs come exclusively from the
validated JWT subject. Request bodies and query parameters cannot select the actor.
Current database eligibility is checked in addition to JWT role authorization.

## Routes

| Method | Route                             | Permission / visibility                              |
| ------ | --------------------------------- | ---------------------------------------------------- |
| POST   | `/api/payments/transfers`         | Active CUSTOMER; must own source account             |
| GET    | `/api/payments/{id}`              | Active CUSTOMER owning source or destination account |
| GET    | `/api/payments`                   | Same ownership scope, including inbound funding      |
| GET    | `/api/accounts/{id}/transactions` | Active CUSTOMER owning this account                  |
| POST   | `/api/admin/payments/funding`     | Active ADMIN; simulated EUR funding only             |
| GET    | `/api/admin/payments/{id}`        | Active ADMIN; may inspect any payment                |

Transfer body:

```json
{
  "sourceAccountId": "00000000-0000-0000-0000-000000000001",
  "destinationAccountId": "00000000-0000-0000-0000-000000000002",
  "amount": 12.34
}
```

Funding body contains only `destinationAccountId` and `amount`. Amounts must be
positive, with at most 17 integer digits and 2 fractional digits. Currency is fixed
to EUR. The existing account/user eligibility, locking, sufficient-funds, overflow,
ledger reconciliation, and atomic outbox guarantees remain in force.

The related review/audit endpoints require current ACTIVE/ADMIN authorization:

| Method | Route                                   | Meaning                                             |
| ------ | --------------------------------------- | --------------------------------------------------- |
| GET    | `/api/admin/fraud-reviews`              | Filtered paginated queue                            |
| GET    | `/api/admin/fraud-reviews/{id}`         | Investigation and separate payment/execution states |
| POST   | `/api/admin/fraud-reviews/{id}/approve` | Validated justification; identity only from JWT     |
| POST   | `/api/admin/fraud-reviews/{id}/reject`  | Atomic rejection/audit/outbox; no journal           |
| GET    | `/api/admin/audit-logs`                 | Filtered append-only canonical review audit history |

Decisions return 200/replay metadata, conflicts 409 and missing reviews 404. Their
intrinsic `(review, action, reviewer, normalized justification)` retry contract is distinct
from financial Idempotency-Key. Approval can remain PENDING or end in business rejection;
never infer financial completion from approval. Customer APIs expose only safe lifecycle,
not ML evidence, administrator justification or audit data. See the
[full review API](../../docs/fraud-review-api.md) for filters, pagination and DTOs.

## Idempotency and outcomes

Financial POSTs require exactly one nonblank `Idempotency-Key` header, at most 128
Java string characters. Keys are opaque and scoped by actor and payment type.
Different financial data with the same scoped key returns 409. Equivalent supported
decimal representations share the same request fingerprint.

- New durable payment: **201 Created**, `Idempotent-Replay: false`.
- Existing matching payment: **200 OK**, `Idempotent-Replay: true`.
- Both responses include `Location` pointing to the appropriate payment GET route
  and the existing PaymentResponse body.
- Business rejection is a durable payment outcome, so a new REJECTED payment also
  returns 201. Inspect `status` and `failureCode`; it has no financial ledger entries.
- Posting infrastructure failure: **503**, safe ErrorResponse, payment `Location`,
  and replay metadata. The durable intent remains recoverable as PENDING unless a
  commit succeeded but its acknowledgement was lost; GET the resource to determine
  the actual state. Retry the identical POST with the same key, never a new key.
- Acceptance failure before an intent commits: **503** without a payment Location.
  Retrying the identical request/key is safe.

New/replay classification comes from the unique-key-protected acceptance transaction,
not a preliminary existence check. Legacy Java service methods retain their original
return values and exception behavior; REST submission methods add transport metadata.
At the Phase 4 baseline, no automatic recovery worker or Kafka publisher was included; Phase 6 adds the opt-in relay and bounded async deferred-posting worker, not generic PENDING recovery.

## Reads and pagination

Customer payment detail/list visibility is based on current ownership of either
referenced customer account, not just who initiated the payment. This includes
PENDING and REJECTED payments. Unrelated or missing payment IDs both return 404.
Admin inspection does not grant customers admin access, and ADMIN tokens cannot use
customer-only routes.

Payment lists and account transaction history accept `page` (default 0) and `size`
(default 20, range 1–100). Negative pages, unsupported numeric values, and offsets
exceeding Integer.MAX_VALUE return 400. Sort is fixed: `createdAt DESC, id DESC`.
Client-supplied sort or actor parameters do not alter this policy.

Responses use a stable page envelope:

```json
{ "content": [], "page": 0, "size": 20, "totalElements": 0, "totalPages": 0 }
```

Transaction history comes exclusively from completed payments' customer ledger
entries, with one row per account posting. PENDING and REJECTED intents do not
appear in this history. Entries contain `id`, `paymentId`, `accountId`, `type`,
`side`, positive `amount`, `currency`, and `createdAt`. For customer liabilities,
DEBIT means outgoing value and CREDIT means incoming value. This is not a running
balance snapshot.

Payment DTOs exclude actor entities, credentials, hashes, idempotency keys, internal
versions, journal transaction IDs, and outbox contents. Missing or non-owned account
history requests return the same 404. Page results contain DTOs, not JPA entities.

## Errors and limitations

Validation and malformed requests return structured 400 errors; missing/non-owned
resources return 404; conflicting keys return 409; infrastructure failures return
safe 503 errors. Missing/invalid/stale JWTs return 401 and wrong roles return 403.
Filter-level authentication errors retain Spring Security's existing response format.

Offset pagination has deterministic tie ordering, but separate requests do not share
a snapshot: concurrent inserts can shift page boundaries. Deep offsets and exact
counts may be expensive. There are no rate limits, recovery workers, application-
specific lock timeouts, Kafka, fraud detection, or frontend changes in this milestone.

## Phase 4 completion and verification

The completed Phase 4 backend includes the payment persistence model, customer/system
ledger accounts, immutable balanced journals, simulated funding, customer transfers,
shared durable acceptance/posting, and the endpoints above. V1/V2/V3 are preserved.
Acceptance commits independently of posting; posting atomically updates balances,
ledger, terminal payment state and outbox. Only SQLSTATE 40P01/40001 trigger bounded
whole-posting retries (three attempts). Journal consistency and balance reconciliation
are also checked by PostgreSQL at commit, not only in Java.

Full-suite verification on 2026-12-15: **298 passing tests; zero failures, errors or
skips**, including MockMvc/PostgreSQL cases and a real TCP HTTP smoke. See the
[financial integrity review](financial-integrity-review.md) for evidence and technical
debt. Deployment role separation, fingerprint compatibility, recovery automation and
scaling of reconciliation/offset counts remain outstanding. Kafka publishing, fraud
detection and frontend functionality are future phases, not implemented API features.

## Milestone 6.3 checkpoint

The API and synchronous payment execution above remain unchanged. V4 and the separately
enabled terminal outbox relay add post-commit Kafka delivery, sequencing, leased claims,
retry/failure tracking and sanitized diagnostics. They do not enable fraud requests,
asynchronous transfers or a new financial consumer. Publication failures do not undo
completed payments. See the [outbox operating guide](../../docs/outbox-publisher.md).
The Phase 4 counts and future-scope statements above are historical; the 6.3 checkpoint
verification was 360 passing tests on 2026-12-17, including the financial HTTP smoke.

## Milestone 6.4 checkpoint

Default transfer and funding behavior remains synchronous. The disabled async acceptance
foundation preserves DTOs, endpoints and idempotency metadata: after an explicitly approved
DB cutover and matching node configuration, new transfers return 201 PENDING and matching
replays return 200/current state without posting. Approval, eligibility and funds must be
rechecked before gated posting; funding stays synchronous. No consumer/scorer or live
cutover is enabled. See [async foundation](../../docs/asynchronous-transfer-foundation.md).
Verification on 2026-12-17: 386 passing backend tests, zero failures/errors/skips.

## Milestone 6.5 checkpoint

The opt-in fraud-result consumer now validates/correlates decisions, durably deduplicates
with its inbox and joins ledger posting in the same transaction before acknowledging
Kafka. High risk remains public PENDING/internal REVIEW_REQUIRED; no review-release API
is added. Funding and all HTTP contracts remain unchanged; admission and the consumer
flag default off, with no model or live cutover. See [consumer guide](../../docs/fraud-result-consumer.md).
Final validation on 2026-12-17: 451 passing backend tests, zero failures/errors/skips.
