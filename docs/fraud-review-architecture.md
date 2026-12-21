# Fraud review and audit foundation — Phase 8.1 / 8.2

**Current REST extension:** [Phase 8.4 API contracts](fraud-review-api.md) expose the
existing decision service and safe investigation/audit reads; this document retains
its original milestone scope. No frontend or admission activation is added.

**Current extension:** [Phase 8.3 decision commands](fraud-review-decisions.md) now add
current-admin decision authorization, post-commit approval posting and durable recovery.
This document retains the V9/8.1–8.2 foundation scope; V10 extends its execution authority
without changing V9 or original ML evidence. No REST/UI or admission activation is added.

This milestone adds review persistence and audit guarantees on `feature/fraud-review-audit`.
It does not add decision execution, REST endpoints, frontend review UI, approval of a
high-risk transfer, a model/policy seed or asynchronous activation. Existing ML evidence,
HTTP/payment idempotency, ledger guards and default-disabled admission remain unchanged.

## Relationships and ownership

```mermaid
erDiagram
    payments ||--o| fraud_reviews : "one review per payment"
    transfer_assessments ||--o| fraud_reviews : "original accepted assessment"
    fraud_reviews ||--|{ audit_logs : "canonical state history"
    users ||--o{ fraud_reviews : "reviewer identity"
    users ||--o{ audit_logs : "historical actor identity"
```

A review is a separate lifecycle, not another payment status. `PENDING -> APPROVED` and
`PENDING -> REJECTED` are the only metadata transitions; final review rows are immutable.
An APPROVED or REJECTED review **does not** complete/reject the payment, change its workflow,
consume a fraud result, release a hold, publish an event or move money. No application
approval/rejection command exists yet. The original ML outcome remains REVIEW_REQUIRED;
`valid_transfer_assessment` still cannot authorize posting from that outcome.

The review references the existing `transfer_assessments`, policy, result binding and
logical consumer inbox instead of duplicating scores, features, model binaries or raw
event bodies. Its UUID deliberately equals the source assessment UUID, making historical
backfill identity deterministic without creating new ML evidence. One review per payment
and a unique assessment link make later reassessment/generation advancement separately
scoped design work, not an implicit retargeting of an existing review.

## V9 database schema

Backend Flyway `V9__fraud_reviews_and_audit_logs.sql` is forward-only. V1–V8 are preserved.
PostgreSQL types are used with explicit CHECK/FK/unique constraints rather than native
SQL enums; matching Java enums live in `com.securepay.enums`.

### fraud_reviews

| Column        | Type          | Constraints / meaning                                                                            |
| ------------- | ------------- | ------------------------------------------------------------------------------------------------ |
| id            | UUID          | Primary key, equal to assessment_id                                                              |
| payment_id    | UUID          | NOT NULL, UNIQUE, RESTRICT FK to payments                                                        |
| assessment_id | UUID          | NOT NULL, UNIQUE; composite FK (assessment_id,payment_id) to transfer_assessments(id,payment_id) |
| status        | VARCHAR(20)   | NOT NULL, default PENDING; PENDING / APPROVED / REJECTED                                         |
| origin        | VARCHAR(20)   | NOT NULL, LIVE / BACKFILL; immutable; new runtime inserts permit LIVE only                       |
| reviewer_id   | UUID          | RESTRICT FK to users; NULL while pending, mandatory for final metadata                           |
| justification | VARCHAR(2000) | NULL while pending; mandatory non-whitespace text for final metadata                             |
| decided_at    | TIMESTAMPTZ   | NULL while pending; server-generated for final transition                                        |
| created_at    | TIMESTAMPTZ   | NOT NULL; server creation/detection time, immutable                                              |
| updated_at    | TIMESTAMPTZ   | NOT NULL; server-owned and no earlier than creation                                              |
| version       | BIGINT        | NOT NULL, starts at 0, nonnegative; must increase exactly once on final transition; JPA @Version |

Insert guards require a pending TRANSFER with a current accepted REVIEW_REQUIRED result
and matching inbox/binding event/hash/model identity. Pending decision fields must all
be NULL. State/identity/version guards prohibit no-op pending edits, reopening, final
rewrites, retargeting and backdating. At a final metadata transition, the reviewer must
currently be ACTIVE and ADMIN; a shared user-row lock serializes concurrent role/status
changes. Server timestamps cannot be backdated by an INSERT/UPDATE caller.

Indexes: unique payment/assessment keys; `(status,created_at,id)` for deterministic queue
pagination; partial `(reviewer_id,decided_at,id)` for assigned historical metadata.
Deletion and truncation, including cascade truncation, are rejected.

### audit_logs

| Column                                 | Type          | Constraints / meaning                                                                           |
| -------------------------------------- | ------------- | ----------------------------------------------------------------------------------------------- |
| id                                     | UUID          | Primary key, database-generated                                                                 |
| review_id / payment_id / assessment_id | UUID          | NOT NULL; composite RESTRICT FK to the same fraud_reviews row                                   |
| source_event_id                        | UUID          | NOT NULL; original accepted assessment result event, FK to transfer_assessments.result_event_id |
| action                                 | VARCHAR(30)   | REVIEW_CREATED / REVIEW_BACKFILLED / REVIEW_APPROVED / REVIEW_REJECTED                          |
| actor_type                             | VARCHAR(20)   | SYSTEM / MIGRATION / USER                                                                       |
| actor_id                               | UUID          | RESTRICT user FK; mandatory only for human decisions                                            |
| actor_role                             | VARCHAR(20)   | ADMIN snapshot for a human decision, NULL for system/migration                                  |
| previous_status / new_status           | VARCHAR(20)   | NULL -> PENDING creation, or PENDING -> final metadata                                          |
| justification                          | VARCHAR(2000) | Exact decision justification, absent for creation/backfill                                      |
| recorded_at                            | TIMESTAMPTZ   | NOT NULL, server-owned append time                                                              |
| database_role                          | VARCHAR(63)   | NOT NULL, actual current database connection role; not a claimed human identity                 |

`UNIQUE(review_id,new_status)` permits one canonical creation and at most one final audit.
A BEFORE INSERT guard matches all event, actor, correlation, status and justification
fields against the guarded review and original assessment; forged metadata is rejected.
UPDATE, DELETE and TRUNCATE are forbidden. Indexes `(payment_id,recorded_at,id)` and partial
`(actor_id,recorded_at,id)` support deterministic history reads.

This is a typed **review-scoped audit foundation**, not an arbitrary JSON/request logging
system. Passwords, bearer tokens, raw HTTP DTOs and unnecessary PII must never be copied
into justifications or history. Wider application auditing needs a separately reviewed
schema/action extension, not unrestricted payloads.

## Transaction boundaries and automatic creation

1. The existing result processor reserves the logical inbox, locks the payment/users/
   accounts in the established order, validates correlation and binds the first result.
2. Updating the accepted assessment to REVIEW_REQUIRED creates a pending LIVE review and
   canonical SYSTEM audit through database triggers, inside that same transaction.
   No fake JWT/background administrator is introduced.
3. A commit-time trigger also checks creation after all evidence writes, covering a
   binding written after the assessment. A deferred review constraint requires the
   exact correlated committed RECORDED inbox receipt. PROCESSING/unbound/quarantined
   evidence cannot become a committed review.
4. Review insertion automatically calls `append_fraud_review_audit`. Both initial and
   final metadata changes have mandatory automatic canonical audits; any audit failure
   rolls back the assessment, binding, inbox, review and audit together. Kafka may be
   acknowledged only after the existing processor's transaction commits.
5. `AuditPersistenceService.recordReviewState` joins an existing transaction using
   MANDATORY propagation and invokes the same idempotent database function. It accepts
   only a review UUID; action, actor and timestamps derive from guarded database state.
   It cannot independently commit or manufacture an actor/event payload.

Reviews are created for accepted review decisions even if the workflow enters a policy
technical hold. They do not clear that hold or imply posting eligibility. LOW_RISK,
ERROR, invalid/mismatched, unbound or quarantined results do not create reviews.
A conservative REVIEW_REQUIRED is never promoted merely because its score is low.

Java entities have lazy relationships; `AuditLog` is Hibernate @Immutable. Narrow read
repositories omit save/delete operations. The review repository provides payment lookup,
status pagination and an explicit row-lock query for later decision services. Future
callers must preserve payment -> sorted users -> sorted accounts -> review -> audit lock
order; a review lock alone is neither authentication nor financial authorization.

## Safe migration and operational boundaries

V9 takes ACCESS EXCLUSIVE locks on the participating payment/workflow/assessment/binding/
inbox tables, then creates/backfills metadata and installs guards in the Flyway
transaction. Coordinate a maintenance window and pause result consumers before deployment;
no zero-downtime/mixed-version rollout is claimed.

For existing pending transfers with an accepted correlated REVIEW_REQUIRED result:

- Create one PENDING review using the original assessment UUID as its deterministic ID.
- Set origin BACKFILL and record a MIGRATION / REVIEW_BACKFILLED event at migration time.
- Leave reviewer, justification and decided_at NULL; never infer a human decision or
  pretend the metadata existed at the historical assessment timestamp.
- Preserve original assessment IDs, hashes, scores, receipt times, request/transport
  bytes, payment status, balances and ledger/outbox records. Legacy v1 evidence is linked,
  not upgraded with invented balances or made eligible for automatic posting.
- Refuse a pre-existing REVIEW_REQUIRED queue row lacking the required accepted evidence.
  Flyway rolls the schema/backfill back atomically; investigate rather than fabricate
  a receipt, decision, balance or approval. A second successful migrate is a no-op.

Source evidence can remain reviewable metadata after its posting deadline expires;
this is not authority to execute it. There are no new retention/deletion endpoints.
Normal database DML cannot rewrite history, but a database superuser/schema owner can
still disable/drop triggers. Restricted runtime roles, DDL separation, backups and
operational access controls remain required production hardening.

## Verification

The targeted PostgreSQL tests cover automatic creation and duplicate delivery, current
and legacy migration/backfill, rollback on inconsistent history, model-evidence
preservation, current-admin/justification checks, append-only DML guards, caller/audit
failure rollback, concurrent duplicate/final metadata writes and stable pagination.
They use disposable Testcontainers databases; no development data is accessed and ordinary
financial tests keep admission, topic provisioning, publisher and consumer flags off.
Test-only direct SQL exercises foundation state constraints, not an application decision
API or a production approval path.

**Verified 2026-12-21:** Java 21 targeted execution passed **29 tests** (26 foundation,
three upgrade cases), zero failures/errors/skips. The complete backend `clean test`
passed **561 tests in 44 classes**, zero failures/errors/skips, using a private build
and Maven cache with disposable PostgreSQL 17/Kafka Testcontainers infrastructure.
Existing Mockito/dynamic-agent JVM warnings were retained. Frontend, Python and browser
suites were not rerun: their code/configuration and public contracts are unchanged.

An explicit ordering regression initially reproduced a missing review when the assessment
was recorded before its result binding. The commit-time creation check fixes that gap;
the regression now passes. Review metadata decisions still fail the original financial
approval predicate and leave the payment/ledger untouched. Legacy v1 and v2 upgrades
preserve event bytes/result evidence and create one migration-time pending record; an
ambiguous queue fails and rolls back V9 rather than inventing history.

Reproduce from `backend/` with Java 21 and Docker:

```sh
./mvnw -Dtest=FraudReviewFoundationIntegrationTest,FraudReviewMigrationIntegrationTest test
./mvnw clean test
```

### Implementation map

| Layer        | Files / responsibility                                                                                                                                                                                                                                                                                                                               |
| ------------ | ---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Migration    | [V9](../backend/src/main/resources/db/migration/V9__fraud_reviews_and_audit_logs.sql): tables, constraints, canonical audits, automatic reviews and deterministic safe backfill                                                                                                                                                                      |
| Entities     | [FraudReview](../backend/src/main/java/com/securepay/entity/FraudReview.java), [AuditLog](../backend/src/main/java/com/securepay/entity/AuditLog.java): lazy relationships, optimistic version and immutable history mapping                                                                                                                         |
| Enums        | [FraudReviewStatus](../backend/src/main/java/com/securepay/enums/FraudReviewStatus.java), [FraudReviewOrigin](../backend/src/main/java/com/securepay/enums/FraudReviewOrigin.java), [AuditAction](../backend/src/main/java/com/securepay/enums/AuditAction.java), [AuditActorType](../backend/src/main/java/com/securepay/enums/AuditActorType.java) |
| Repositories | [FraudReviewRepository](../backend/src/main/java/com/securepay/repository/FraudReviewRepository.java), [AuditLogRepository](../backend/src/main/java/com/securepay/repository/AuditLogRepository.java): read/queue/history access and future review lock                                                                                             |
| Service      | [AuditPersistenceService](../backend/src/main/java/com/securepay/service/AuditPersistenceService.java): mandatory caller-joining canonical persistence; call after state changes have reached the DB, not before a future ORM flush                                                                                                                  |
| Tests        | [Foundation tests](../backend/src/test/java/com/securepay/integration/FraudReviewFoundationIntegrationTest.java), [upgrade tests](../backend/src/test/java/com/securepay/integration/FraudReviewMigrationIntegrationTest.java)                                                                                                                       |

README, PLAN and AGENTS receive bounded current-milestone/design links; no unrelated
Phase 7 finalization commits are merged into this branch by the implementation task.

## Deferred scope

Later milestones must bind reviewer identity exclusively to authenticated current ADMIN
principals, enforce the complete review/business policy and implement authorized commands,
audit-visible API/UI and explicitly reviewed financial-gate extensions. They must not
rewrite ML outcomes, clear holds as a shortcut or post merely because a review row says
APPROVED. Reassessment/new-generation review behavior, expired evidence handling,
pagination/API authorization and sensitive justification presentation are not implemented
here. Default asynchronous admission stays disabled.
