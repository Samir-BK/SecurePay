# Fraud review decisions and recovery — Phase 8.3

**Completed Phase 8 scope:** [REST decisions and reads](fraud-review-api.md),
[admin UI](../frontend/docs/fraud-reviews.md) and [customer lifecycle](customer-payment-lifecycle.md)
are implemented on top of this service. See [completion](phase-8-completion.md) and
[real-model/crash/browser evidence](phase-8-integration-review.md). The original 8.3
validation below is historical; the final backend count is 676 and overall count 1,522.
Admission, Kafka/client defaults, original ML evidence and financial rules are unchanged.

## Commands, identity and identical retries

`approve(reviewId, justification)` and `reject(reviewId, justification)` derive the
operator UUID exclusively from the authenticated security context. They reuse the
existing ADMIN principal check, then verify ACTIVE/ADMIN from the current database.
The operator joins the same sorted shared user-lock set as the payment parties and
is revalidated under lock. A stale ADMIN claim, suspended/demoted database user,
customer, anonymous or malformed principal cannot decide or replay a decision.

Justification is mandatory, nonblank and at most 2,000 Java characters after outer
whitespace stripping. Internal text/case remains exact; clients must retain the original
reason across uncertain retries. The normalized tuple `(review UUID, decision, reviewer
UUID, justification)` defines identical retry behavior. An identical retry returns the
original decision with `replayed=true`; a different action, reason or administrator
conflicts. No new payment/idempotency key is created. Final review metadata remains
irreversible and cannot be reopened to retry posting.

Commands require a pending payment and REVIEW_REQUIRED workflow with the original
accepted correlated assessment/binding/receipt. Technical/eligibility holds are not
cleared through this command. Approval additionally requires a current eligible source
actor and fresh eligible v2 model/policy evidence. Rejection can close an active review
after expiry or policy revocation because it grants no money; it cannot clear unrelated
holds. Raw reviewer identity or status supplied by an HTTP body must never become
authoritative. Not-found/conflict/validation exceptions are service-domain errors;
HTTP mappings are deferred to the REST milestone.

## Transaction boundaries

```mermaid
sequenceDiagram
    participant Admin as Authenticated administrator
    participant S as FraudReviewService
    participant DB as PostgreSQL
    participant R as Existing retry worker / immediate kick
    participant L as Shared LedgerPostingService
    Admin->>S: approve(review ID, original reason)
    S->>DB: REQUIRES_NEW: locks + review APPROVED + canonical audit + execution intent
    DB-->>S: Commit decision and READY intent
    S->>R: After successful commit, attempt same payment
    R->>DB: Short REQUIRES_NEW fenced claim; commit attempt/lease
    R->>L: Joining posting transaction; no fabricated JWT
    L->>DB: Fresh gates + balances + journal/entries + payment/workflow + terminal outbox + DONE
    DB-->>L: Commit all financial effects together
    L-->>S: Current payment status, possibly still PENDING on recoverable failure
```

Approval commits the final review, its DB-generated audit and a READY execution intent
**before** calling the posting engine. A process death in that window leaves durable
work. Infrastructure failure after approval cannot undo the decision. It may return
APPROVED with a PENDING payment; approval is not a completion claim. Identical retries
may attempt the same due work but never reset its budget, change its reviewer or create
a new intent. The response reads current payment status in its own transaction.

Rejection uses **one REQUIRES_NEW transaction** for the final review, canonical audit,
execution proof, terminal payment/workflow REJECTED and `PaymentRejected.v1` outbox event.
Its fixed failure code is `FRAUD_REVIEW_REJECTED`; free-text justification is not copied
to the public payment/outbox. No journal or balance change occurs. Any audit, outbox or
other failure rolls back the complete rejection command. Existing payment-key/fingerprint
history and terminal event deduplication are preserved.

These commands own independent commits like existing payment acceptance. Avoid wrapping
them in an outer transaction that already holds financial rows; such composition can
self-block. An outer caller rollback cannot undo a separately committed review decision.
No external Kafka send occurs in either decision transaction.

## V10 — explicit human execution authority

V9's metadata-only approval cannot authorize money: the existing ML predicate and
assessment CHECKs permit consumption only for LOW_RISK. Rewriting the ML verdict or
converting its immutable RECORDED inbox receipt to DEFERRED would corrupt evidence.
The forward-only V10 therefore adds `fraud_review_executions` and extends the shared DB
posting gate with a **separate audited human authority**, leaving
`valid_transfer_assessment` strictly LOW_RISK.

| Column                    | Type / invariant                                                                        |
| ------------------------- | --------------------------------------------------------------------------------------- |
| review_id                 | UUID PK, RESTRICT FK to the final review                                                |
| payment_id                | UUID NOT NULL UNIQUE, RESTRICT payment FK; must match review                            |
| audit_id                  | UUID NOT NULL UNIQUE, RESTRICT audit FK; canonical matching final decision/actor/reason |
| decision                  | VARCHAR(20), APPROVED / REJECTED; immutable identity                                    |
| stage                     | VARCHAR(10), READY / RUNNING / HELD / DONE                                              |
| attempts                  | INTEGER, 0..5, never decreases or grows by more than one per update                     |
| due_at                    | TIMESTAMPTZ, NOT NULL; ordered due work                                                 |
| lease_token / lease_until | UUID / TIMESTAMPTZ; present exactly while RUNNING                                       |
| applied_at                | TIMESTAMPTZ; server-written consumption marker, immutable once set                      |
| last_error_code           | VARCHAR(40); bounded infrastructure/invariant/exhaustion/not-postable codes             |
| created_at                | TIMESTAMPTZ, server-written immutable creation time                                     |

A partial `(due_at,review_id)` index covers READY/RUNNING work. Identity changes,
DONE/HELD rewrites, counter resets, deletion and truncation are rejected. Deferred checks
prohibit a PENDING payment from committing consumed/DONE/rejection work and require
terminal actions to commit their matching terminal payment. Existing V1–V9 bytes are
unchanged. No policy, verdict, activation or legacy execution intent is backfilled.

Historical V9 metadata-only final decisions remain final metadata. They are **not**
automatically promoted into financial authority, including by identical command replay.
Adoption would need a separate explicitly approved/audited procedure; none is supplied.

Approval posting requires the matching immutable review/audit/intent, current assessment,
model/policy correlation, original accepted receipt and valid v2 eligibility snapshot.
It retains the original deadline and requires an enabled unrevoked policy and currently
eligible approving administrator. The terminal commit rechecks freshness under shared
policy/reviewer locks. A pending/rejected review, missing intent, held work, legacy missing
snapshot, revoked/expired evidence or mismatched audit cannot authorize posting.

The shared engine still revalidates source ownership, payer/owner eligibility, active
EUR accounts, exact amount, current funds and destination overflow. It posts the existing
balanced immutable journal/entries and event in one transaction. Business failure can
produce an APPROVED review with a REJECTED payment (e.g. INSUFFICIENT_FUNDS). Actor/policy
ineligibility can instead leave approved work on hold. Neither rewrites the final review.

The ML result stays REVIEW_REQUIRED with its original score, hashes, reason codes,
model/threshold and received timestamp. Its consumed_at stays NULL; V10's applied_at
records human execution separately. The original ML inbox receipt remains RECORDED.
Terminal outbox contracts retain their existing original-assessment causation; the
human audit is linked explicitly through the execution intent.

## Locks, retries and recovery

The shared hierarchy remains payment -> shared users in PostgreSQL UUID order ->
accounts in UUID order -> workflow/assessment/policy -> review -> execution/audit.
Scalar identity lookups do not initialize mutable JPA state before locks. The approving
reviewer is included in sorted user locks in **all** shared transfer execution paths,
not appended after account locks. Immutable final decisions and payment row locks ensure
only one financial posting under concurrent approvals, customer retries and recovery.

`FraudReviewExecutionService` uses the existing joining `postAssessedTransfer` engine,
not separate monetary logic. Claims commit before work, reserve an attempt and a
30-second lease; expired abandoned claims are reclaimable, without heartbeat extension.
Worker financial/disposition transactions have 10-second budgets. A claim's row remains locked while executing; an expired abandoned lease can
be reclaimed after a crash. Failure dispositions require the live matching token, so a
stale worker cannot hold/rewrite newly claimed healthy work.

The existing `FraudResultRetryWorker` hosts both original deferred-result and reviewed
execution work, alternating priority under its existing total batch budget. There are
no new Kafka retry topics or independent scheduler. It remains enabled only by the
existing fraud-consumer flag, which defaults false. The after-commit command kick and
an identical authenticated retry can attempt persisted work independently of scheduling;
none enables new asynchronous admission.

Each claim allows up to three deadlock/serialization transaction attempts, reusing the
shared posting classifier. Durable claims are capped at five; permitted transient retry claims use
1/5/30/120-second backoff, then the fifth failure is held (no further automatic claim). Crash recovery preserves attempts, identities and
final decisions. Infrastructure failure to record a disposition leaves the committed
lease for recovery. Invariants, exhaustion or non-postable authorization create HELD
work/technical hold without silently resetting counters or clearing existing holds.
Existing telemetry uses bounded RETRY outcomes; a dedicated execution-backlog gauge,
operator redrive command and UI are not added in this milestone.

No background worker fabricates an administrator/customer JWT. Operator approval is the
immutable audited source of authority; current participants and approving-administrator
eligibility are still rechecked from DB state. Database owner/superuser access remains
trusted and requires production DDL/role hardening; normal DML guards do not protect
against a schema owner disabling triggers.

## Validation and limits

Targeted PostgreSQL tests cover authenticated/current-role authorization, canonical
retries and conflicts, concurrent approval/rejection, post-commit interruption, rejection
audit/outbox rollback, late financial rollback, funds/overflow/frozen-account checks,
changed ownership/eligibility/policy, expiry, claim fencing/exhaustion, SQL bypass
attempts, migration preservation and duplicate-posting prevention. Worker tests cover
shared fairness/budgets and configuration wiring.

**Final validation:** the targeted suite passed **54 tests** (36 decision/financial cases,
four upgrade cases, two worker tests and 12 consumer-configuration cases). The complete
Java 21 backend `clean test` passed **601 tests in 46 classes**, zero failures/errors/skips.
This adds 40 cases to the prior 561-test baseline. Verification used private build/cache
directories and disposable PostgreSQL 17/Kafka Testcontainers; existing JVM/Mockito agent
warnings were retained. Frontend/Python/browser suites were not rerun because those
sources and JSON/event contracts are unchanged; the existing frontend failure-code
schema accepts the new fixed rejection code through its safe string/fallback contract.

Review found and fixed a stale failure-disposition hazard: a stale claim could otherwise
hold a newer healthy execution's workflow. Failure updates now require the live matching
token/stage/lease, and only a successful fenced update can change the workflow. The
regression proves a reclaimed job remains healthy and posts once. Concurrent identical
approvals and opposite decisions have one canonical decision/audit and exactly the
expected zero/one journal. Late outbox failure rolls all financial effects back while
the prior approval remains durable.

Recovery tests inject interruption after approval commit, abandon/expire a durable
claim, force a real PostgreSQL late-effect failure and exhaust retries. Those original 8.3 tests were not an OS-kill qualification. Milestone 8.7 subsequently
verified actual backend SIGKILL and natural lease recovery; multi-node failover, broker
disaster restore and production load remain unqualified. All resources are disposable; no development data or ML
artifacts are modified.

Run from `backend/` with Java 21 and Docker:

```sh
./mvnw -Dtest=FraudReviewDecisionIntegrationTest,FraudReviewMigrationIntegrationTest,FraudReviewRetryWorkerTest,FraudResultConsumerConfigurationTest test
./mvnw clean test
```

Original assessment deadlines remain bounded to five minutes. Expired approvals or
HELD work cannot be made postable by rewriting deadlines, verdicts or final review
metadata. Reassessment/generation advancement, audited intervention/adoption of old
metadata-only decisions and dedicated metrics remain future work. Decision REST endpoints,
consistent API errors and the review frontend are implemented in 8.4/8.5. Async admission stays disabled by default;
no live cutover or model retraining is introduced.
