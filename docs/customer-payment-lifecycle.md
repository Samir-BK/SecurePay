# Customer payment lifecycle — Phase 8.6

**Phase 8 is complete:** see [completion](phase-8-completion.md) and
[8.7 real-model/browser evidence](phase-8-integration-review.md). The 8.6 implementation
and original test counts below are historical; final validation is 676 backend and 385
frontend tests within 1,522 total. Bounded refresh/privacy rules remain current. No suites
were rerun for documentation finalization and default admission remains disabled.

This read/presentation milestone reuses the [payment REST API](../backend/docs/payment-api.md)
and existing financial services. It adds no payment state, workflow mutation, schema
migration, financial endpoint or asynchronous activation. Admission remains disabled by
default; synchronous simulated funding and all posting/fraud gates are unchanged.

## Additive API contract

`PaymentResponse` now includes `lifecycleStatus`. All previous fields, types, routes,
HTTP statuses, Location headers, Idempotent-Replay headers and key/fingerprint rules remain.
The original `status` stays PENDING, COMPLETED or REJECTED and remains the financial truth.
This additive property is a safe customer presentation view, not a financial authorization.
The shared DTO also carries it in administrator payment reads/responses.

| Financial `status` | Server-derived condition                  | `lifecycleStatus` | Meaning                                            |
| ------------------ | ----------------------------------------- | ----------------- | -------------------------------------------------- |
| PENDING            | A canonical fraud review is still PENDING | UNDER_REVIEW      | Awaiting review; no completed posting is confirmed |
| PENDING            | Every other pending case                  | PROCESSING        | Nonterminal; completion is not guaranteed          |
| COMPLETED          | Regardless of review metadata             | COMPLETED         | Financial posting committed                        |
| REJECTED           | Regardless of review metadata             | UNSUCCESSFUL      | Durable rejected payment; no financial journal     |

Approval alone is never COMPLETED. An approved payment awaiting execution or held by
fresh checks remains PROCESSING; a later insufficient-funds rejection is UNSUCCESSFUL.
Historical metadata-only final decisions cannot make a pending payment terminal. A pending
review can coexist with an operational hold: UNDER_REVIEW does not promise that an
administrator can release the payment or that a decision will occur by a particular time.
Processing also includes recoverable/held states without exposing their internal reasons.

Example nonterminal customer response (illustrative identifiers only):

```json
{
  "id": "11111111-1111-4111-8111-111111111111",
  "type": "TRANSFER",
  "sourceAccountId": "22222222-2222-4222-8222-222222222222",
  "destinationAccountId": "33333333-3333-4333-8333-333333333333",
  "amount": 12.34,
  "currency": "EUR",
  "status": "PENDING",
  "failureCode": null,
  "createdAt": "2026-01-01T10:00:00Z",
  "completedAt": null,
  "lifecycleStatus": "UNDER_REVIEW"
}
```

The existing endpoints supply this view:

- POST `/api/payments/transfers` (new/replayed transfer response).
- GET `/api/payments/{id}` (current owner-scoped payment snapshot).
- GET `/api/payments` (owner-scoped paginated snapshots).

No new customer endpoint is needed. A newly accepted payment can still be rejected and
return 201; never infer completion from HTTP status. Ordinary Java response producers
retain the previous constructor, using the financial-status fallback; authorized REST
queries enrich pending reviews. Legacy frontend responses without the new property remain
accepted: PENDING falls back conservatively to PROCESSING, never guessed UNDER_REVIEW.
New contradictory or unsupported lifecycle values are rejected by frontend validation.

## Authorization, privacy and consistency

Identity comes exclusively from authenticated JWT credentials. Existing current database
CUSTOMER eligibility and source-or-destination ownership checks run before projection.
Unrelated and missing payment IDs both return 404; lists contain only visible payments.
A batch of at most the authorized page's pending IDs is used for one review lookup, avoiding
per-payment review queries. The repository projects only payment UUIDs with pending reviews,
not model evidence. Completed/rejected pages require no review SQL.

Customer responses still expose only the existing safe fields plus lifecycleStatus. They
never include probabilities, thresholds, model versions, assessment IDs/payloads, workflow
internals, reviewer identity, administrator justifications or audit records. Fixed safe
failure codes, including FRAUD_REVIEW_REJECTED, keep their existing contract; a human
justification is never copied into failureCode. API tests maintain exact response-field
allowlists rather than permitting arbitrary extras.

Read queries use a read-only REPEATABLE_READ transaction for a coherent payment/review
snapshot within a request. Separate requests and offset pages do not share that snapshot;
the next read may reveal a transition. This introduces no financial locks or state writes.

Transfer acceptance/posting still commit through the original services and transactions.
The controller then obtains the committed owner-scoped response projection. If that final
read fails after a payment committed, a safe 503 retains the payment Location and original
new/replay metadata, so the existing key/payload recovery remains possible. A read failure
never re-posts, rejects or rolls back an already committed financial operation.

## Customer presentation and progress

Transfer results, payment cards and payment details show Processing, Under review, Completed
or Unsuccessful labels. Transfer results/details include an accessible Accepted → current
processing/review → terminal step indicator, not an estimated percentage or completion ETA.
Only a financially COMPLETED record displays confirmed completion. No probability, model
policy, admin investigation link or justification is presented to customers.

Exact monetary behavior is unchanged: Axios keeps numeric JSON text, lossless-json parses
it before Zod, amounts become bigint cents, and shared utilities format EUR without Number
rounding. The lifecycle property adds no monetary calculation. Safe rejection messages
remain fixed; untrusted backend messages are not echoed.

## Bounded GET refresh

Customer payment detail and the currently visible payment-history page schedule at most
**12 automatic GET refreshes per actor/resource view**, with a **five-second gap** after a
settled read. Initial fetches, explicit manual reads and external cache-invalidations are separate. A pending page is
read once per scheduled attempt, not once per row. Network latency/browser throttling can
extend elapsed time: this is a request budget, not a one-minute completion deadline.

The budget is consumed on attempts, not just successes. Refresh stops for terminal results,
failed reads, budget exhaustion, unmount or a non-customer session. Reconnect/window-focus
GET retries are disabled for these queries so they cannot bypass the budget. The manual
refresh/status button remains available after pausing. Navigating to a different resource
or mounting a new view starts a new view budget; this is not a global rate limit.

A transfer result auto-checks only an already accepted, known PENDING intent through its
existing GET status-check path. UNCERTAIN, CONFLICT and BLOCKED intents are not automatically
reconciled or retried. No timer invokes the financial POST/retry command or generates a
new idempotency key. A failed transfer status check preserves the original intent and
existing uncertainty guidance. The pause notice explicitly says pending does not mean failed
and warns against submitting a replacement.

## Completion and session isolation

A confirmed COMPLETED result invalidates the current customer's account and transaction
history query prefixes once per newly observed completed payment in that view. Active reads
refresh; inactive reads are marked stale for their next use. PENDING/UNDER_REVIEW/REJECTED
observations do not infer balance changes. Existing transfer checks also retain their
original account/payment/history invalidation behavior.

All queries remain owner-keyed and cancellation-aware. Timers check the active user object,
are cancelled on identity/view changes and cannot use an old actor callback to poll a new
session. Existing AuthProvider credential binding, session-revision checks and private
query/mutation-cache cleanup remain in force. Completion invalidation touches only the
current owner's cache; it does not populate any other customer's data.

Viewing payment history/details never calls the original transfer intent's accept/check
operation. It may refresh financial reads, but it does not clear an uncertain-transfer
warning or its boolean reload marker. Original keys/payloads and explicit retry semantics
remain in the [existing frontend recovery workflow](../frontend/docs/reference.md).

## Implementation and verification

Backend additions/changes: PaymentLifecycleStatus, PaymentLifecycleRepository, additive
PaymentResponse, manual mappers, authorized PaymentQueryService and the transfer controller's
post-commit projection/error metadata. LedgerPostingService, PaymentAcceptance, TransferService,
review decisions/recovery, migrations and runtime configuration are unchanged.

Frontend additions/changes: payment schema/fallback, shared lifecycle chips/progress/pause
notice, bounded read hook, completion invalidation hook, existing history hooks and customer
transfer/history/detail pages. No new dependency or configuration flag is introduced.

From `backend/` with Java 21 and Docker:

```sh
./mvnw -Dtest=PaymentLifecycleStatusTest,CustomerPaymentLifecycleIntegrationTest,PaymentApiIntegrationTest,FraudReviewApiIntegrationTest test
./mvnw clean test
```

From `frontend/` with the preferred Node version:

```sh
npm run lint
npm run typecheck
npm test
npm run format:check
npm run build
```

**Verified 2026-12-21 UTC:** the targeted backend run passed **102 tests**. The complete
Java 21 backend suite passed **669 tests in 49 classes**, zero failures/errors/skips.
Nineteen added cases cover lifecycle precedence/mapping, canonical pending-review metadata,
approval versus actual completion, held work, insufficient funds, both owners/unrelated
users, role/status authorization, exact safe response fields, batched pagination, HTTP
replay/conflicts and post-commit response-read failure recovery. Existing real HTTP/Kafka
and financial smoke tests explicitly permit only the additive safe field and now assert
processing/review/completed lifecycle values while retaining their ledger/recovery checks.

The complete frontend suite passed **383 tests in 27 files**, including **22 added cases**.
Lint with zero warnings, strict TypeScript, full frontend formatting and production build
passed on Node 24.21.0. Coverage includes old/new response parsing, contradictory lifecycle
rejection, maximum exact amounts, no sensitive projection extras, bounded/cancelled GETs,
completion invalidation, private session/cache isolation, review presentation and original
transfer-key/payload recovery. A stale refresh failure pausing a new same-actor session was
reproduced; callbacks now fence failure handling to the original active user object.

Tests use disposable PostgreSQL/Kafka and synthetic test-source assessments only. V1–V10,
financial services/recovery, runtime defaults, Docker and dependency manifests are unchanged.
Existing compiler/JVM-agent and JSDOM canvas warnings were retained. No development data,
real scorer activation, new full-stack customer-browser/Playwright, visual/screen-reader
qualification or Python regression result is implied. Bounded refresh pauses still require
manual checking; PROCESSING/UNDER_REVIEW cannot promise completion or automatically release
held/expired work. Original uncertain-payment details remain necessary for safe recovery.
