# Admin fraud review REST API — Phase 8.4

**Completed Phase 8 contract:** this API backs the [administrator UI](../frontend/docs/fraud-reviews.md).
The [completion report](phase-8-completion.md) records all milestones and reused 8.7 evidence
(1,522 passing tests, 26 zero-discrepancy checks). The original 8.4 test counts below are
historical; no regression suite is rerun for finalization. Admission remains disabled.

This API exposes the existing [review decision service](fraud-review-decisions.md).
It adds no financial execution path, migration, frontend or admission activation.
Asynchronous transfer admission remains disabled by default. Review metadata,
original model evidence and actual payment completion are separate concepts.

## Authentication and response safety

All five endpoints require `Authorization: Bearer <access-token>` with ADMIN role.
The existing JWT converter checks the current database user, ACTIVE status and matching
role claim on every request. Read services independently check current ACTIVE/ADMIN
eligibility; decision services preserve their ordered eligibility locks. A reviewer
is derived exclusively from authenticated JWT credentials. Request-supplied actor or
reviewer fields cannot change it; `reviewerId` and `actorId` below are read filters only.

Missing/invalid/expired JWTs, missing/inactive users and stale role claims return **401**
using existing security responses. An authenticated active CUSTOMER receives **403**.
An eligibility change discovered after authentication also returns **403** through the
existing error DTO. There are no public investigation or audit endpoints.
Successful responses carry `Cache-Control: no-store`; clients should also avoid persistent
caching and clear admin query data when sessions change.

Explicit response DTOs exclude passwords, emails, request fingerprints, idempotency keys,
model digests, raw event/inbox payloads, database roles, internal failure diagnostics,
leases and lease tokens. Justifications and historical actor UUIDs are intentionally
visible to administrators only. Treat justifications as untrusted plain text, never HTML,
and do not put credentials or unnecessary personal data in them.

## Endpoints

| Method | Path                                    | Successful response                           |
| ------ | --------------------------------------- | --------------------------------------------- |
| GET    | `/api/admin/fraud-reviews`              | 200, paginated review summaries               |
| GET    | `/api/admin/fraud-reviews/{id}`         | 200, investigation details                    |
| POST   | `/api/admin/fraud-reviews/{id}/approve` | 200, decision and current payment status      |
| POST   | `/api/admin/fraud-reviews/{id}/reject`  | 200, decision and current payment status      |
| GET    | `/api/admin/audit-logs`                 | 200, paginated canonical review audit records |

`id` is the review UUID, not a payment or account UUID. Unknown review UUIDs return
**404** for details and decisions. A valid list filter matching no rows returns an empty
page with **200**, including unknown referenced UUIDs. Audit data currently covers review
creation/backfill and decisions, not arbitrary application activity.

## Pagination and filters

Both lists accept `page` (default 0, nonnegative) and `size` (default 20, 1–100).
`page * size` must not exceed 2,147,483,647. Pages are zero-based. The shared envelope is:

```json
{ "content": [], "page": 0, "size": 20, "totalElements": 0, "totalPages": 0 }
```

Review list filters (all optional, combined with AND):

| Parameter     | Type / meaning                                          |
| ------------- | ------------------------------------------------------- |
| `status`      | PENDING, APPROVED or REJECTED                           |
| `paymentId`   | UUID                                                    |
| `reviewerId`  | UUID, matches a final decision reviewer                 |
| `createdFrom` | ISO-8601 instant, inclusive review creation lower bound |
| `createdTo`   | ISO-8601 instant, exclusive review creation upper bound |

Audit list filters (all optional, combined with AND):

| Parameter      | Type / meaning                                                        |
| -------------- | --------------------------------------------------------------------- |
| `reviewId`     | UUID                                                                  |
| `paymentId`    | UUID                                                                  |
| `actorId`      | UUID, matches a human historical actor                                |
| `action`       | REVIEW_CREATED, REVIEW_BACKFILLED, REVIEW_APPROVED or REVIEW_REJECTED |
| `recordedFrom` | ISO-8601 instant, inclusive audit append lower bound                  |
| `recordedTo`   | ISO-8601 instant, exclusive audit append upper bound                  |

Instants must fall within UTC years 0001–9999; a supplied lower bound must precede the
upper bound. Invalid UUIDs/enums/dates, blank values, repeated parameters, unsupported
filters or sort parameters, and invalid pagination return **400**. Enums are case-sensitive.
There is deliberately no arbitrary SQL sort, free-text search or unsupported score filter.

Reviews sort by `createdAt DESC, id DESC`; audits by `recordedAt DESC, id DESC`.
The UUID tie-breaker makes equal timestamps deterministic. Count/content reads share a
read-only REPEATABLE_READ snapshot within each request. Offset pages are not a durable
snapshot across multiple requests: refresh/restart pagination when the queue changes.
No database locks are taken merely to view a review.

## Investigation response

`GET /api/admin/fraud-reviews/{id}` returns:

- `review`: `id`, `paymentId`, `assessmentId`, independent `status`, `origin` (LIVE/BACKFILL),
  nullable `reviewerId`/`decidedAt`, `createdAt`, exact `amount`, `currency`, current
  `paymentStatus`, `workflowStage` and nullable `executionStage`. Lists use this same summary.
- `justification`: null while pending, original normalized final justification otherwise.
- `payment`: the existing safe PaymentResponse contract (`id`, `type`, source/destination
  account UUIDs, amount, currency, status, failureCode, createdAt, completedAt and additive
  lifecycleStatus).
- `assessment`: original `id`, request/result event UUIDs, `generation`, `requestSchemaVersion`,
  `policyVersion`, result `modelVersion`, original `outcome`, `riskProbability`, `threshold`,
  `senderBalanceSnapshot`, `recipientBalanceSnapshot`, `receivedAt` and `deadline`.
- `execution`: null when there is no V10 execution intent. Otherwise `stage`, `attempts`,
  nullable `nextAttemptAt` (READY only) and nullable `appliedAt`.

All timestamps are ISO-8601 instants; UUIDs are strings. Money and probabilities remain
JSON decimal numbers backed by Java BigDecimal. Frontend clients must use their existing
lossless JSON parsing and bigint monetary utilities, never JavaScript Number for money.
Balances here are **immutable pre-execution snapshots**, not current available balances.
Legacy v1 snapshots/threshold can be null; missing evidence is never replaced with zero.
No policy default is substituted for the historical result threshold.

Execution stages are READY (queued/retry due), RUNNING (claimed), HELD (blocked) and DONE
(terminal financial handling committed). DONE can accompany a REJECTED payment; it does
not itself mean funds moved. An APPROVED review can still have PENDING or REJECTED payment
status. Workflow stages expose the existing bounded state enum, including technical and
eligibility holds. A final legacy metadata-only review can have null execution: this API
never manufactures authority or an intent for it.

## Decisions and retry semantics

Both POST endpoints accept the same body, with **no reviewer identity**:

```json
{ "justification": "Reviewed the original assessment and supporting evidence" }
```

Justification must be a JSON string, nonblank after Java `strip()`, with at most 2,000
characters after normalization. Missing, null, non-string, malformed or oversized input
returns **400**. Existing unknown-body-field compatibility is retained, but such fields
cannot supply an actor. JSON booleans/numbers are not converted into justification text.

An approval response can be:

```json
{
  "reviewId": "11111111-1111-4111-8111-111111111111",
  "paymentId": "22222222-2222-4222-8222-222222222222",
  "status": "APPROVED",
  "paymentStatus": "PENDING",
  "replayed": false
}
```

Both first decisions and identical retries return **200**. `Idempotent-Replay: false/true`
matches the `replayed` body field. No new Idempotency-Key contract is introduced: the
existing immutable identity is `(review, action, authenticated reviewer, normalized
justification)`. A different action, reason or administrator after a final decision,
an ineligible workflow, or an unactionable historical decision returns **409**.
Leading/trailing whitespace is stripped; case and internal whitespace remain significant.

Approval/audit/intent commit before the service triggers financial execution. A successful
approval response is not a guarantee of payment completion: posting can remain pending,
be held, or reject for fresh funds/eligibility/account/overflow constraints. Read the
review details or existing admin payment endpoint to reconcile. Approval does not extend
the assessment deadline, clear holds or enable a default-disabled scheduler.

Rejection commits review, audit, rejected payment, workflow and outbox atomically without
a journal. Its payment failure code is `FRAUD_REVIEW_REJECTED`. Original ML REVIEW_REQUIRED
evidence stays unchanged after either human decision. Existing retries/recovery consult
all financial and fraud gates; this controller cannot bypass them.

After an uncertain POST/network failure, retry the same endpoint/review with the same
justification and original administrator session; never switch action/reviewer/reason to
force a new attempt. A **503** may occur after approval has already committed (for example,
a later status read fails). Reconcile persisted details and use an identical retry.
There is no cancel, reopen, reassess, budget-reset or redrive endpoint in this milestone.

## Audit response and errors

Audit `content` items contain `id`, `reviewId`, `paymentId`, `assessmentId`, `sourceEventId`,
`action`, `actorType` (SYSTEM/MIGRATION/USER), nullable `actorId`/`actorRole`, nullable
`previousStatus`, `newStatus`, nullable `justification` and `recordedAt`. Actor UUID/role
are the original audit snapshot, not an assertion of current eligibility. Creation audits
have no human actor or justification. Audit records remain append-only.

MVC errors use the existing ErrorResponse fields: `timestamp`, `status`, `error`,
`message`, `path` and `validationErrors`. Missing resources return 404; decision conflicts
409; malformed bodies/query validation 400; database/transaction availability failures
503 with a generic safe message. Field validation populates `validationErrors`; malformed
JSON and query errors use generic messages without echoing submitted bodies or SQL.
401/403 security-filter responses retain existing application conventions.

## Verification

Run with Java 21 and Docker from `backend/`:

```sh
./mvnw -Dtest=FraudReviewApiIntegrationTest,FraudReviewDecisionIntegrationTest,PaymentApiIntegrationTest test
./mvnw clean test
```

Tests use disposable PostgreSQL 17, actual JWT encoding/validation and MockMvc's complete
Spring MVC/security pipeline. Test-only assessment fixtures do not enable asynchronous
admission or introduce a production policy/verdict seed. No frontend or live activation verification is claimed here.

**Verified 2026-12-21 UTC:** targeted execution passed **119 tests**: 49 REST cases,
36 decision/financial cases and 34 existing payment API cases. The full Java 21 backend
`clean test` passed **650 tests in 47 classes**, zero failures/errors/skips. Actual JWT
encoding/expiry and stale-user authorization, filters/pagination/date boundaries, maximum
exact monetary JSON, DTO field exclusions, validated/normalized justification, decision
conflicts/replays/concurrency, pending/held execution and insufficient-funds outcomes are
covered. Numeric JSON justification coercion was reproduced and blocked locally, with a
regression test. No global Jackson coercion, security convention or financial path changed.

V1–V10 and existing resource/configuration bytes remain unchanged. Documentation links,
formatting, source/test parity and changed-file secret/path checks passed. Existing
compiler deprecation/JVM agent warnings were retained. Frontend, Python and browser suites
were not rerun. No OS-crash or new multi-node qualification is claimed; the existing
[decision recovery limits](fraud-review-decisions.md) still apply. Offset pagination and
exact counts may require further indexing/cursor design for larger operational datasets.
