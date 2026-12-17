# Milestone 6.1 — Event-driven payments architecture

**Status: proposed for approval; design only.** Prepared on 2026-12-17 on
`feature/event-driven-payments`, against the Phase 5 implementation at `410eceb`.
No Kafka configuration, dependency, migration, Java/Python/frontend runtime change or
fraud model is implemented by this document. It proposes contracts and required changes
for later approved milestones; it does not activate asynchronous transfers.

**Implementation checkpoint:** Milestone 6.3 adds the [terminal-event outbox relay](outbox-publisher.md),
V4 sequencing/transport/claim metadata and durable sanitized quarantine. [Milestone 6.4](asynchronous-transfer-foundation.md) adds V5 policy/workflow/assessment persistence,
atomic request acceptance and fraud gates behind explicit DB/application controls. Default
execution remains synchronous. [Milestone 6.5](fraud-result-consumer.md) now implements the
opt-in validated result consumer, V6 inbox/bindings/retry persistence and joining ledger
core; flags remain off and no scorer or live cutover is activated.
Milestone 6.2 implements the local Kafka,
client settings and opt-in topic foundation described in [Kafka setup](kafka-local-setup.md).
The user authorized that milestone against this design. Its broker is pinned at 4.4.0,
matching Boot-managed clients. The remaining model, reassessment, review and operating changes and transfer
cutover below remain future approval gates; the design itself makes no runtime changes.

## 1. Decisions for approval

1. Three business topics, keyed by payment UUID, with strict versioned JSON contracts
   and separate sanitized dead-letter topics. No financial request goes directly from
   an HTTP controller to Kafka.
2. At-least-once transport plus PostgreSQL outbox/inbox and semantic uniqueness. Do not
   claim exactly-once delivery or a distributed Kafka/PostgreSQL transaction.
3. Keep the existing public payment statuses and DTO. Separate transfer workflow and
   assessment records express technical retries, review and holds while public status
   stays PENDING. No journal/balance movement before valid successful fraud assessment.
4. LOW_RISK results permit an attempt to post, not a guarantee of funds or eligibility.
   Recheck everything under the existing financial locks. REVIEW_REQUIRED stays pending;
   only a later approved Phase 8 review can authorize it after a successful assessment.
5. Keep administrator simulated funding synchronous and outside the fraud gate. Kafka
   downtime must not become a new synchronous funding dependency.
6. Use per-payment outbox sequencing separate from JPA versions, leased relay claims,
   durable consumer deduplication/retry work, and database checks against fraud bypass.
7. No fund reservations, fake production approval or synchronous fallback after cutover.
   Phase 6 infrastructure can be implemented disabled, but transfer cutover waits for a
   real approved Phase 7 assessor/policy and a separately approved rollout.

Approval of this proposal is not permission to implement all Phase 6 milestones at once.
Broker/client image versions, actual model artifacts and risk thresholds are not selected
here. Topic names, schemas and operational defaults below are concrete proposals.

## 2. Current implementation and preserved guarantees

[PaymentAcceptance](../backend/src/main/java/com/securepay/service/PaymentAcceptance.java)
commits a PENDING payment in REQUIRES_NEW without an outbox request event.
[TransferService](../backend/src/main/java/com/securepay/service/TransferService.java) then
calls [LedgerPostingService](../backend/src/main/java/com/securepay/service/LedgerPostingService.java)
synchronously. The latter requires an authenticated principal and opens another
REQUIRES_NEW transaction. It locks payment → users in PostgreSQL UUID order → accounts
in UUID order, rechecks business conditions and posts or durably rejects.

[V3](../backend/src/main/resources/db/migration/V3__create_payment_ledger.sql) enforces
immutable terminal payment identity, one matching balanced two-line journal for a completed
payment, no journal for PENDING/REJECTED, immutable/sealed ledger entries, and reconciled
nonnegative customer balances. Amounts are exact EUR cents with a maximum individual
value of 99,999,999,999,999,999.99. Transfer entries debit the source liability and credit
the destination liability. Funding debits SIMULATED_CLEARING_EUR and credits a customer
liability. Preserve all of these rules.

Existing outbox rows contain PaymentCompleted.v1 or PaymentRejected.v1, have immutable
content, and are unique by `(payment_id, aggregate_version)`. They are never published
today. `published_at` and `attempts` exist, but there is no lease, retry scheduling,
consumer inbox or Kafka dependency. API idempotency is `(initiated_by, type, key)` and its
canonical fingerprint must remain unchanged.

## 3. Target flow and trust boundaries

```mermaid
sequenceDiagram
    participant UI as Customer
    participant API as Spring API
    participant DB as SecurePay PostgreSQL
    participant Relay as Outbox relay
    participant K as Kafka
    participant Risk as Python risk service
    participant RiskDB as Risk-owned store
    participant Worker as Backend result consumer
    UI->>API: Transfer + original Idempotency-Key
    API->>DB: One TX: PENDING + workflow + request outbox
    DB-->>API: Commit
    API-->>UI: 201 PENDING + Location
    Relay->>DB: Short leased claim
    Relay->>K: PaymentRequested.v1 (outside DB TX)
    K-->>Relay: Broker acknowledgement
    Relay->>DB: Fence-checked publication metadata
    K->>Risk: Request (duplicates possible)
    Risk->>RiskDB: Persist deduplicated job
    Risk->>RiskDB: Immutable assessment + result outbox
    Risk->>K: FraudAssessmentCompleted.v1 via relay
    K->>Worker: Result (duplicates possible)
    Worker->>DB: One TX: inbox + assessment + fresh checks + posting/rejection + outbox
    DB-->>Worker: Commit
    Worker->>K: Commit consumed offset
    UI->>API: GET original payment
    API-->>UI: PENDING / COMPLETED / REJECTED
```

Only the backend writes the financial database. Python receives immutable transaction
facts, assesses risk and writes only its own job/result/outbox store with separate
credentials. It never writes balances, journals, financial payment states or backend
assessment approvals. Its durable store may share a PostgreSQL server locally but must
use a separate database/role without access to SecurePay financial tables.

A successful assessment is an authenticated service result for the _current_ assessment
ID/generation and immutable request fingerprint, produced by an approved actual model
and policy, with no technical error. A producer-name header is not authentication.
Kafka ACLs bind result publication to the assessor principal; shared/remote environments
require authenticated encrypted transport. Local plaintext is limited to isolated local
networks/loopback listeners, never a deployment security model.

JWTs authorize acceptance and reads/replays. Workers do not carry user JWTs or invent a
SecurityContext. They derive the actor/accounts/amount from the locked persisted payment
and recheck current ownership and eligibility using a narrowly scoped internal service.
Logout or expiry of the original browser JWT does not cancel an already accepted intent;
no cancellation API is added. Current account/user ineligibility must still block posting.

## 4. Topics, keys and groups

| Topic                                | Producer                                         | Consumer/group                                                         | Key                                                                | Proposed retention     |
| ------------------------------------ | ------------------------------------------------ | ---------------------------------------------------------------------- | ------------------------------------------------------------------ | ---------------------- |
| `securepay.payment-requests.v1`      | Backend outbox relay                             | Python `securepay-risk-requests-v1`                                    | Canonical lowercase payment UUID                                   | 7 days, delete policy  |
| `securepay.fraud-assessments.v1`     | Risk-service result outbox relay                 | Backend `securepay-fraud-results-v1`                                   | Same payment UUID                                                  | 7 days, delete policy  |
| `securepay.payment-events.v1`        | Backend outbox relay                             | Future independent audit/notification groups; never a posting consumer | Same payment UUID                                                  | 30 days, delete policy |
| `securepay.payment-requests.v1.dlq`  | Authorized request-side diagnostics publishers   | Restricted operations tooling                                          | Original payment UUID when safely known, otherwise quarantine UUID | 14 days                |
| `securepay.fraud-assessments.v1.dlq` | Authorized result-side diagnostics publishers    | Restricted operations tooling                                          | Same rule                                                          | 14 days                |
| `securepay.payment-events.v1.dlq`    | Authorized terminal-event diagnostics publishers | Restricted operations tooling                                          | Same rule                                                          | 14 days                |

Propose three partitions per business topic initially, and matching DLQ partition counts.
Choose/pin KRaft broker images and Boot-managed Spring Kafka/client versions after the
6.2 compatibility check; no `latest` tag. Local single-broker RF=1/min.insync.replicas=1
is disposable-only and tolerates no broker-disk loss. A resilient deployment target uses
RF=3/min.insync.replicas=2 with `acks=all`; availability/capacity must be verified before
claiming that deployment exists. Disable automatic topic creation; provision/configure
explicitly. Retention values are operational proposals, not legal retention advice.

Partition by payment, not account: it groups one saga without forcing all activity on a
busy customer account into one partition. PostgreSQL account locks protect concurrent
spending across different payment keys. There is **no FIFO spending guarantee** and no
ordering across topics. Keep a topic's partition count fixed while active sagas depend
on it; scaling via repartitioning requires an explicit drain/version migration.

Consumers must tolerate duplicates, stale generations and late records even within a
key. Publisher lease expiry can allow a stale sender's duplicate to appear after a newer
record. Kafka ordering and idempotent producers do not replace correlation/state guards.

## 5. Versioned wire contracts

### Common business-event envelope (all fields required)

| Field              | Type / invariant                                                                                                                                             |
| ------------------ | ------------------------------------------------------------------------------------------------------------------------------------------------------------ |
| `eventId`          | UUID generated once and durably persisted by its producer; stable across retries/replay                                                                      |
| `eventType`        | Exactly one of the four v1 types below; must match topic and producer                                                                                        |
| `schemaVersion`    | Integer `1`; must agree with eventType and topic major                                                                                                       |
| `producer`         | `securepay-backend` or `securepay-fraud`; checked against allowed topic principal, not trusted as proof itself                                               |
| `occurredAt`       | UTC RFC 3339 timestamp from immutable persisted event creation; not regenerated at publish time                                                              |
| `paymentId`        | Payment UUID; equals Kafka record key                                                                                                                        |
| `correlationId`    | Same payment UUID                                                                                                                                            |
| `causationId`      | Prior causal event UUID, or null for initial HTTP-origin request/funding outcome                                                                             |
| `aggregateType`    | `PAYMENT` for backend events; `FRAUD_ASSESSMENT` for risk results                                                                                            |
| `aggregateId`      | paymentId for PAYMENT; assessmentId for FRAUD_ASSESSMENT                                                                                                     |
| `aggregateVersion` | Nonnegative integer: backend payment's JPA version snapshot, or risk-owned assessment version (1 for its immutable final result); not a global event counter |
| `sequence`         | Positive integer, monotonic within that producer-owned aggregate stream; persisted independently of JPA version                                              |
| `payload`          | The exact type-specific object below                                                                                                                         |

Use UTF-8 JSON, a string key serializer, a byte-array value serializer and JSON Schema draft 2020-12 contracts to
be added in a later implementation milestone. The tables here are the normative v1
schema definition: all listed fields required, no unlisted object properties, UUID and
UTC date-time formats checked, strings bounded as specified. Validate before invoking
business services; reject duplicate JSON keys, invalid UTF-8, non-finite numeric tokens and unknown fields. Sequence/version integers are bounded to signed 64-bit values. Never deserialize arbitrary Java class/type headers. Domain cross-field
constraints below require application checks in addition to JSON Schema.

Reusable scalar constraints:

```json
{
  "$schema": "https://json-schema.org/draft/2020-12/schema",
  "$defs": {
    "uuid": { "type": "string", "format": "uuid" },
    "money": {
      "type": "string",
      "pattern": "^(0|[1-9][0-9]{0,16})\\.[0-9]{2}$",
      "not": { "const": "0.00" }
    },
    "sha256": { "type": "string", "pattern": "^[0-9a-f]{64}$" },
    "riskScore": { "type": "string", "pattern": "^(0\\.[0-9]{6}|1\\.000000)$" },
    "versionName": { "type": "string", "minLength": 1, "maxLength": 64 }
  }
}
```

Monetary values are canonical two-decimal **strings** on Kafka, not JSON numbers or
minor-unit doubles. Java uses BigDecimal, TypeScript bigint cents and Python Decimal.
Backend execution always uses the persisted payment, not a message-supplied amount.
Scores are bounded decimal strings, not money. Any later ML feature transformation is
non-authoritative and must not become a financial arithmetic path.

Payloads must omit JWTs, passwords, signing keys, idempotency keys, email/names, account
numbers and raw request bodies. Account UUIDs/fingerprints remain sensitive financial
metadata: restrict access and do not call them anonymous. Reject oversize records above
64 KiB before business decoding; schema scalar limits and canonicalization prevent
unbounded fields. Kafka max record/batch settings must accommodate this explicit cap.

### 5.1 PaymentRequested.v1

Topic: requests; producer: backend; aggregate: PAYMENT. Requests are for TRANSFER only.

| Payload field                             | Type / rule                                                                                |
| ----------------------------------------- | ------------------------------------------------------------------------------------------ |
| `paymentType`                             | Constant `TRANSFER`                                                                        |
| `sourceAccountId`, `destinationAccountId` | UUID; distinct; equal persisted payment IDs                                                |
| `amount`, `currency`                      | money string; constant `EUR`; equal persisted payment                                      |
| `requestFingerprint`                      | sha256 hex of the existing canonical request_hash; do not change HTTP fingerprint format   |
| `acceptedPaymentVersion`                  | Nonnegative integer snapshot at this assessment request                                    |
| `assessmentId`                            | New UUID per logical assessment generation, not per delivery retry                         |
| `assessmentGeneration`                    | Positive 32-bit integer, increments only on authorized reassessment                        |
| `policyVersion`, `expectedModelVersion`   | versionName, resolved from an approved catalog before enabling acceptance                  |
| `expectedModelDigest`                     | sha256 of the approved immutable model artifact                                            |
| `assessmentDeadline`                      | UTC date-time, persisted backend deadline, initially proposed request creation + 5 minutes |

Initial request causationId is null; reassessment references the previous causal request
or result event. Duplicated publication retains eventId, sequence, deadline, assessmentId
and exact bytes. A new generation gets a new assessmentId/eventId and higher sequence
but keeps the original payment ID, fingerprint and API idempotency key.

### 5.2 FraudAssessmentCompleted.v1

Topic: assessments; producer: risk; aggregate: FRAUD_ASSESSMENT, aggregateId=assessmentId,
aggregateVersion=1 and sequence=1. causationId is the exact PaymentRequested eventId.

| Payload field                                  | Type / rule                                                                                |
| ---------------------------------------------- | ------------------------------------------------------------------------------------------ |
| `assessmentId`, `assessmentGeneration`         | UUID / positive 32-bit integer; echo the request                                           |
| `requestFingerprint`, `acceptedPaymentVersion` | Echo request bindings, not a claim about current financial state                           |
| `policyVersion`, `modelVersion`, `modelDigest` | Approved versions/artifact; nullable model fields only for ERROR when loading failed       |
| `outcome`                                      | `LOW_RISK`, `REVIEW_REQUIRED` or `ERROR`                                                   |
| `riskScore`                                    | riskScore string for successful outcomes; null for ERROR                                   |
| `reasonCodes`                                  | Array, at most 10 allowlisted codes of at most 64 characters each; no free-text/PII        |
| `errorCode`                                    | null on success; one of MODEL_UNAVAILABLE, FEATURE_UNAVAILABLE, EVALUATION_FAILED on ERROR |

LOW_RISK and REVIEW_REQUIRED both mean evaluation succeeded. Backend independently
checks the returned score/outcome against the **same persisted policy**; a low-risk
claim inconsistent with that policy is quarantined, never promoted. Thresholds, model
selection and production allowlists must be approved in Phase 7; there is no default
allow policy. A conservative REVIEW_REQUIRED is never upgraded merely because its score
would permit LOW_RISK. ERROR cannot authorize posting or manual release.

Deadline/validity is checked against backend persisted state and backend/database time,
not extended by producer timestamps. An assessment ID has one authoritative immutable
result. The risk-owned job/result store enforces uniqueness and reuses the same result
event/body across duplicate inputs; nondeterministic recomputation is not a new verdict.
A conflicting second result for that ID is a security incident/quarantine, not last-write
wins. Already committed financial history is never undone by a late conflicting record.

Example successful result (synthetic IDs/digests; **not** an approved model/policy):

```json
{
  "eventId": "00000000-0000-4000-8000-000000000003",
  "eventType": "FraudAssessmentCompleted.v1",
  "schemaVersion": 1,
  "producer": "securepay-fraud",
  "occurredAt": "2026-12-17T10:00:02Z",
  "paymentId": "00000000-0000-4000-8000-000000000001",
  "correlationId": "00000000-0000-4000-8000-000000000001",
  "causationId": "00000000-0000-4000-8000-000000000002",
  "aggregateType": "FRAUD_ASSESSMENT",
  "aggregateId": "00000000-0000-4000-8000-000000000004",
  "aggregateVersion": 1,
  "sequence": 1,
  "payload": {
    "assessmentId": "00000000-0000-4000-8000-000000000004",
    "assessmentGeneration": 1,
    "requestFingerprint": "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
    "acceptedPaymentVersion": 0,
    "policyVersion": "example-policy.v1",
    "modelVersion": "example-model.v1",
    "modelDigest": "bbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbbb",
    "outcome": "LOW_RISK",
    "riskScore": "0.100000",
    "reasonCodes": [],
    "errorCode": null
  }
}
```

### 5.3 PaymentCompleted.v1 / PaymentRejected.v1

Topic: payment-events; producer: backend; aggregate: PAYMENT. These preserve the current
terminal type names and existing payload fields. Kafka has no current deployed consumers;
wrapping the existing immutable payload is a new transport contract, not an API DTO change.

| Payload field          | Type / rule                                                                    |
| ---------------------- | ------------------------------------------------------------------------------ |
| `paymentId`            | UUID equal to envelope paymentId                                               |
| `type`                 | TRANSFER or SIMULATED_FUNDING                                                  |
| `status`               | COMPLETED for PaymentCompleted.v1; REJECTED for PaymentRejected.v1             |
| `sourceAccountId`      | UUID for transfer; omitted for simulated funding, as in current stored payload |
| `destinationAccountId` | UUID                                                                           |
| `amount`, `currency`   | money string / EUR                                                             |
| `failureCode`          | Required bounded safe code on rejection; omitted on completion                 |

For a new assessed transfer, causationId references its applied risk-result event or
later authorized review event. Funding and historical outcomes may have null causationId.
Existing outbox payload, ID, created_at, payment association and aggregate_version remain
unchanged when transport metadata is backfilled. Do not manufacture assessments for old
completed transfers. A later requirement for extra terminal fields gets an explicit
contract revision rather than mutating old payloads.

### 5.4 Diagnostic event: MessageQuarantined.v1

Each DLQ value has required fields `eventId` (quarantine UUID), `eventType` (constant),
`schemaVersion` (1), `observedAt` (UTC), `originalTopic` (one approved topic),
`originalPartition` (nonnegative integer), `originalOffset` (nonnegative decimal string),
`originalEventId` (UUID or null), `paymentId` (UUID or null), `bodySha256` (sha256), and
`reasonCode` from INVALID_JSON, UNSUPPORTED_SCHEMA, CORRELATION_MISMATCH,
CONFLICTING_EVENT, PUBLISH_POISON or RETRY_EXHAUSTED. No other fields are allowed.
For producer-side poison before a Kafka offset exists, partition/offset are null and
an additional required `source` enum distinguishes OUTBOX from KAFKA; originalEventId
binds the persisted row. This is a separate schema from the business envelope.

Never use an unconfigured recoverer that copies raw bytes, sensitive headers or stack
traces to a DLT. Keep safe metadata/hash and an ACL-protected broker pointer, not raw
malformed payloads in logs/DLQ/storage. After broker retention, malformed original bytes
may be unavailable; require authorized producer correction/re-emission instead of promising
universal replay. DLQ consumers have no financial-posting capability.

## 6. Asynchronous lifecycle and API compatibility

Keep `payments.status` and PaymentResponse unchanged. Use separate internal workflow state:

| Internal transfer stage | Public state | Effect                                                                                            |
| ----------------------- | ------------ | ------------------------------------------------------------------------------------------------- |
| AWAITING_ASSESSMENT     | PENDING      | Request/job durable; zero postings                                                                |
| ASSESSMENT_RETRY_WAIT   | PENDING      | Bounded new-generation scheduling; zero postings                                                  |
| REVIEW_REQUIRED         | PENDING      | Successful high-risk assessment; awaits future authorized review                                  |
| TECHNICAL_HOLD          | PENDING      | Deadline, malformed result, policy/model failure or exhausted retry budget; no automatic approval |
| ELIGIBILITY_HOLD        | PENDING      | Original actor no longer eligible / source ownership inconsistent; no privileged bypass           |
| POST_RETRY_WAIT         | PENDING      | Valid decision received; durable posting retry task, expiry rechecked before execution            |
| COMPLETED               | COMPLETED    | Valid fraud gate + fresh business checks + existing atomic journal/balances/outcome               |
| REJECTED                | REJECTED     | Durable existing business rejection; zero journal/entries                                         |

A worker may directly consume a valid LOW_RISK result and commit posting in the same DB
transaction; no externally visible POSTING state or uncommitted journal is introduced.
The internal stages do not add public enum values such as REVIEW/APPROVED to existing
DTOs. A successful assessment is necessary, never sufficient: insufficient funds,
inactive source/destination account or destination overflow still rejects under current
business codes. Ineligible original actor/source ownership holds rather than impersonating
an authorized customer. HTTP authentication/replay checks retain their current 401/403/404
behavior; the worker's internal hold is not a new public error contract.

No holds/reservations means other transfers may spend the funds during assessment. Recheck
current balances and both owners/accounts under ordered locks; later rejection is expected.
No fairness/FIFO promise is added. Review/reassessment cannot alter the accepted amount,
accounts or fingerprint. No automatic fraud-based terminal rejection is introduced by
6.1: high risk remains review-required, and technical errors remain recoverable holds.

| Existing REST behavior                    | Proposed post-cutover behavior                                                                                                                     |
| ----------------------------------------- | -------------------------------------------------------------------------------------------------------------------------------------------------- |
| New transfer may complete synchronously   | Same URL/body/key, **201 PENDING** after payment + request-outbox commit; no new 202 contract                                                      |
| Matching replay executes recovery posting | **200** with current DTO; preserves eligibility/ownership/hash checks; does not bypass gate, create another assessment or call synchronous posting |
| GET details/history                       | Same DTO/envelope/owner scope and PENDING/COMPLETED/REJECTED semantics                                                                             |
| Changed scoped key reuse                  | Existing 409, no additional intent/event/posting                                                                                                   |
| Acceptance infrastructure failure         | Existing safe 503 without Location if commit not confirmed; same-key retry                                                                         |
| Lost acceptance acknowledgement           | Same-key retry resolves existing intent; never a new key                                                                                           |
| Later scoring/worker outage               | Accepted payment remains PENDING; original HTTP call does not wait for Kafka/scoring or return an eventual worker error                            |
| Funding POST/replay                       | Existing synchronous completion/rejection/503 behavior, ADMIN authorization and atomic system-asset/customer-liability entries                     |

This preserves the wire contract, **not the old completion latency**. Existing clients
already understand PENDING; document the timing change explicitly before cutover. The
current recovery UI can check GET and replay the same POST, but a replay now only returns
status. Keep recovery markers and uncertainty guidance; do not auto-clear them from a
similar history row. No WebSocket, new public progress DTO, cancellation or admin-review
endpoint is added by this proposal.

Broker unavailability does not roll back a healthy acceptance/outbox transaction. Apply
transfer-specific admission limits before acceptance if backlog/disk budgets are unsafe:
return a safe 503 without a new resource, never accept and drop a request. Funding does
not depend on broker acknowledgements and should not inherit transfer-backlog admission
limits, although shared database/storage exhaustion can still affect all services.

## 7. Required forward database changes (proposal, not executable migrations)

Preserve V1/V2/V3, all existing ledger/balance constraints, payment identity immutability,
terminal immutability and idempotency key/fingerprint rules. Suggested next migrations
are V4/V5 after checking actual repository state at implementation time.

| New/extended relation      | Required columns, constraints and indexes                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                               |
| -------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `fraud_policies`           | policy_version VARCHAR(64) PK, immutable model_version VARCHAR(64), model_digest BYTEA length 32, low_risk_threshold NUMERIC with explicit scale<=6 and 0..1 checks, approved_at nullable, enabled BOOLEAN default false, revoked_at nullable and audit timestamps. Require approved non-revoked policy for requests/posting; no seeded default-allow policy. Version content is immutable; revocation metadata is separately guarded. Assessment snapshots reference this policy. No public policy-management API is proposed.                                                                                                                                                                                                                                                                                                                                                                         |
| `transfer_workflows`       | payment_id UUID PK/FK RESTRICT, current_assessment_id UUID, generation INTEGER >0, stage VARCHAR checked to table above, policy_version/model_version/digest snapshot, accepted_payment_version BIGINT >=0, assessment_deadline TIMESTAMPTZ, retry_count INTEGER >=0, next_attempt_at TIMESTAMPTZ nullable, last_error_code VARCHAR(64) nullable, applied_assessment_id UUID nullable FK, created_at/updated_at, version BIGINT for optimistic locking. Partial index on pending due-work stages/next_attempt_at; FK/trigger ties workflow to TRANSFER only.                                                                                                                                                                                                                                                                                                                                            |
| `transfer_assessments`     | id UUID PK; payment_id UUID FK RESTRICT; generation INTEGER >0; request_event_id UUID UNIQUE FK to backend outbox; request_hash BYTEA length 32; policy/model/digest snapshot; deadline TIMESTAMPTZ; result_event_id UUID nullable UNIQUE; outcome checked LOW_RISK/REVIEW_REQUIRED/ERROR when present; risk_score NUMERIC with explicit scale<=6 and 0..1 checks, nullable for ERROR; safe reason/error codes; received_at/consumed_at nullable; immutable final result/content hash BYTEA(32). UNIQUE(payment_id,generation), UNIQUE(id,payment_id); composite FKs ensure current/applied assessment belongs to the same payment.                                                                                                                                                                                                                                                                     |
| `payment_event_streams`    | payment_id UUID PK/FK; last_sequence BIGINT >=0; relay_claim_token UUID nullable, relay_claim_until TIMESTAMPTZ nullable. Short row locking serializes sequence allocation and per-payment relay claims; lease fields paired by CHECK. All payment types, including funding, use this allocator.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                        |
| `outbox_events` extensions | Preserve current ID/payment_id/aggregate_version/event_type/payload/created_at; add event_sequence BIGINT >0, schema_version INTEGER=1 initially, immutable full transport_envelope JSONB and transport_bytes BYTEA (at most 64 KiB), transport_sha256 BYTEA(32), assessment_id UUID nullable (same-payment FK; required for a request), delivery_state checked READY/CLAIMED/PUBLISHED/QUARANTINED, next_attempt_at, last_error_code and claim-token association. Keep attempts monotonic and published_at as first confirmed acknowledgement. Partial due-work index and UNIQUE(payment_id,event_sequence). Add a partial UNIQUE(assessment_id) for request events and a partial UNIQUE(payment_id) for terminal event types. Metadata FKs may be deferred to permit atomic workflow/assessment/request insertion; the assessment and outbox must cross-reference the same payment and request event. |
| `consumer_inbox`           | consumer_name VARCHAR(100), event_id UUID composite PK; body_hash BYTEA(32), payment_id UUID nullable FK, source topic/partition/offset, outcome APPLIED/RECORDED/DEFERRED/QUARANTINED/IGNORED, received_at/processed_at. Stable logical consumer name, shared across instances; not an instance ID. Conflicting bytes for a reused ID are quarantined. No committed IN_PROGRESS receipt without durable leased work.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                   |
| `consumer_retry_tasks`     | id UUID PK; consumer/event composite FK to inbox, immutable validated envelope/hash, due_at, attempts, stage READY/RUNNING/HELD/DONE, lease_token/lease_until, safe error code and timestamps. UNIQUE(consumer_name,event_id), partial due-work index, lease consistency checks.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                        |
| `message_quarantine`       | UUID PK; source coordinates or original outbox ID, nullable safe event/payment IDs, body hash, allowlisted reason, observed_at, resolution/redrive audit metadata and diagnostic publication lease/attempt fields. Unique source identity for malformed no-ID records. Its own diagnostic outbox avoids weakening outbox_events.payment_id NOT NULL/FK for business events. No raw unvalidated body or secrets.                                                                                                                                                                                                                                                                                                                                                                                                                                                                                         |

`aggregate_version` remains a snapshot of Payment.@Version. Do **not** use it as an
arbitrary message counter: PENDING assessments/retries do not advance that version and
the existing terminal event uses the payment version. Replace the old unique
`(payment_id,aggregate_version)` with stream-sequence uniqueness through a forward
migration. One event per semantic action still needs explicit uniqueness/assessment links;
removing the old unique constraint without replacements is not acceptable.

Historical terminal rows receive sequence 1 in their own stream and a deterministic
stored envelope derived from immutable row fields; do not alter original payload or
regenerate event IDs. Initialize counters to the maximum backfilled sequence. Legacy
terminal events have no assessment requirement and must not be interpreted by the risk
service as requests. Because no publisher exists today, choose an explicit audited
bootstrap policy: default publish retained historical terminal events before new events
for each stream, preserving occurredAt; downstream consumers must not treat them as new
money movements. A suppression boundary needs separate approval, never invented acks.

Extend the existing immutable-outbox trigger to protect the new transport fields and
sequence, while permitting only fenced delivery metadata updates and monotonic attempts.
Persist the exact UTF-8 value bytes once, validate that they decode to the stored envelope, and hash those bytes. Relays send transport_bytes without JSON reserialization; JSONB alone does not preserve original wire formatting. Reused eventId with different bytes, even differently formatted JSON, violates the producer contract. Never recompute event bodies from mutable account/profile state at publication time.
Keep published business-event history until an explicit archive/retention policy exists.

### Database fraud gate and historical records

Add forward **deferred constraint triggers** for new transfer journal insertion and
PENDING→COMPLETED transitions. Require the current/applied assessment to match payment,
generation, request hash, policy/model and success result, with a permitted low-risk
outcome, valid deadline at posting/commit and atomically consumed result. Phase 8 may
later extend the rule with an authorized immutable review record for a successful
REVIEW_REQUIRED assessment; ERROR/absent/expired assessment can never be released.
Workflow/assessment changes must also trigger consistency checks to prevent deleting or
retargeting a decision already used by a completed payment. Block deletion/truncation of
these audit records; immutable result data is separate from processing metadata.

Historical completed journals are grandfathered because they already exist and are
sealed, not through a client/app-settable bypass flag. Every _new_ transfer journal,
including a previously accepted legacy PENDING payment, must satisfy the gate after
cutover. No balance-only or alternate repository route may evade it. New async transfer
acceptance must commit its workflow, first assessment and request outbox together; a
deferred consistency check rejects an incomplete accepted saga.

A database gate verifies an authorized persisted assessment, not the honesty of an ML
model or a compromised DB owner. Restrict write roles/consumer capabilities and validate
broker origin/correlation; database constraints complement, not replace, that trust
boundary. Do not put wall-clock expiry in a drifting CHECK expression: validate database
time in the posting/constraint-trigger path, and preserve the historical authorization
time for completed payments rather than retroactively invalidating settled history.

## 8. Transactional outbox publisher

1. In a short transaction, select due **stream heads**, claim a bounded batch using
   `FOR UPDATE SKIP LOCKED`, and issue a random fencing token and 30-second renewable lease.
   Publish only the lowest non-published sequence per payment. Quarantined heads block
   that stream, not unrelated payments. No payment/user/account locks are taken by relay
   transactions, and no transaction is held open during Kafka I/O.
2. Read the stored envelope/hash and publish with paymentId key. Proposed settings:
   enable.idempotence=true, acks=all, max.in.flight.requests.per.connection=1 and bounded
   producer delivery.timeout.ms=20000 (less than lease, plus renewal/fencing margins).
   Keep Kafka retry configuration compatible with idempotence; pin/validate actual client
   properties in 6.2. Fail startup if required producer settings conflict.
3. After successful broker acknowledgement, update delivery metadata only if the claim
   token still matches. Record published_at once and clear the lease. A stale sender
   cannot mark work published or advance the stream after lease takeover.
4. On timeout/unknown acknowledgement/crash, retain the exact ID/body for retry. A broker
   may have committed the record: duplicates are expected. Never mark published before
   acknowledgement, and never rely on producer idempotence across process/session restarts.
5. Retry transient broker failures with full-jitter exponential backoff from 1 second to
   5 minutes and an outage circuit breaker. Alert after 10 attempts/5 minutes and on age;
   leave valid financial intent durably retryable rather than auto-discarding it. Invalid
   schema/serialization is immediate quarantine with a sanitized diagnostic outbox.
6. Explicit, audited replay of an acknowledged record retains its eventId and stored bytes;
   record a delivery/redrive audit, not a new business event or fake fresh assessment.
   Preserve first-ack metadata. If a lone development broker loses its disk, archived
   outbox records and reconciliation enable controlled repair; RF=1 is not resilience.

A lease cannot fence a Kafka send already in flight; late duplicate ordering remains
possible after takeover. Consumers must fence by event IDs, assessment generation and
current database state. Producer idempotence protects a narrower scope than the outbox
crash window, as documented by [Kafka producer configuration](https://kafka.apache.org/40/configuration/producer-configs/).
`SKIP LOCKED` is for queue claims, never for skipping financial account/user checks;
see [PostgreSQL locking semantics](https://www.postgresql.org/docs/17/sql-select.html#SQL-FOR-UPDATE-SHARE).

## 9. Consumer transactions, deduplication and recovery

### Backend fraud-result consumer

- Disable auto offset commit; use one-record transactional handlers initially. Validate
  size/schema/topic/key/origin and compute SHA-256 over the exact value bytes before business work.
- A committed inbox row with the same logical consumer/eventId and hash is a duplicate.
  APPLIED/RECORDED/IGNORED needs no repeat effect. DEFERRED needs no second job. A changed
  body for the same ID is quarantine/security alert, never silently acknowledged as equal.
- For a new valid result, acquire financial locks in the existing order: payment → ordered
  users → ordered accounts. Then lock workflow/assessment and append inbox/outbox metadata
  in consistent order. Derive identities from the payment, not the event. Receiver state,
  reassessment and review writers also start with payment lock; no worker holds a metadata
  lease transaction while waiting for financial locks. Policy-catalog changes do not acquire
  financial locks, avoiding an inverse lock dependency.
- Check current assessmentId/generation, request event causation, fingerprint, accepted
  version, expected model digest/version, policy and persisted deadline. Reassessments
  fence earlier results. An obsolete/late result is recorded IGNORED or causes a technical
  hold as appropriate; it never completes a payment. Terminal duplicates never reopen it.
- Unknown, stale-generation or mismatched messages must not place an unrelated/current
  healthy workflow on hold. Quarantine the input without changing that saga; only a verified
  current assessment failure, revoked policy or its own deadline watchdog may hold it.
- For valid LOW_RISK, persist the immutable result, execute the shared financial core,
  update workflow and terminal outbox, and mark inbox APPLIED **in the same PostgreSQL
  transaction**. Business rejection likewise commits the rejection event and receipt
  together. For REVIEW_REQUIRED, record the successful assessment and review-required
  workflow without a journal; for ERROR, record failure/retry/hold, never approval.
- Commit Kafka offset only after PostgreSQL commits or after durable quarantine/deferred
  work commits. Crash before DB commit redelivers with no effect; crash after commit before
  offset commit redelivers into the inbox/terminal constraints. A SQL failure must not
  leave a committed APPLIED receipt or a financial posting outside the inbox transaction.

The current `postTransfer` checks a caller SecurityContext and opens REQUIRES_NEW.
Simply wrapping it in a consumer @Transactional would **not** atomically include the
inbox. Extract a shared posting core that participates in the caller's transaction
(MANDATORY or explicit transaction-template core), preserving its lock hierarchy and
checks. Keep authenticated funding/API wrappers and their existing transaction boundaries.
Add a narrow internal assessed-transfer entry point, not an unauthenticated public method
that accepts actor/amount from Kafka. Every transfer entry point, including legacy Java
service methods and HTTP replay, must hit the fraud gate after cutover. Do not fabricate
a customer JWT/SecurityContext for a background worker.

Kafka and PostgreSQL are not made atomic by synchronizing two transaction managers;
commit-failure windows still require recovery. This design deliberately uses database
inbox/outbox rather than claiming distributed exactly-once behavior; see
[Spring Kafka transaction synchronization](https://docs.spring.io/spring-kafka/reference/kafka/transactions.html).

### Risk-service requests and semantic deduplication

Python's stable logical consumer inbox creates one durable job per assessmentId/generation
and input fingerprint before acknowledging the request. A job worker performs real
assessment and atomically stores one final immutable result plus a result-outbox row in
the risk-owned database. Unique assessmentId prevents duplicate requests at different
Kafka offsets from generating conflicting verdicts. The relay publishes that stored
result with the same eventId/body after retries; missing acknowledgement cannot trigger
nondeterministic recomputation. Job claims/leases and model execution happen outside long
DB transactions; only the durable first completed result wins, with conflicts alerted.

A technical failure may retry the same unfinished job until its deadline. Once a final
ERROR event exists, it is immutable; further assessment needs a backend-authorized new
generation. Correlate results to the current backend generation even if old requests arrive
late. Use fixture assessors only in isolated tests in Phase 6; no production ALLOW stub.

### Retention and redrive

Keep inbox and semantic-result identity records at least through the maximum payment,
redrive and broker-retention horizon; do not TTL-delete deduplication merely because an
offset advanced. Initial proposal retains identities with payment audit history until an
explicit archive policy is approved. A new consumer-group name is not a permission to
reapply financial effects: logical inbox identity remains stable across deployments.

DLQ records never auto-redrive. An authorized operator can reopen only a QUARANTINED
receipt for unchanged bytes under an audited repair operation; never delete an APPLIED
receipt or reset terminal payment state. Corrected business data gets a new producer event
ID and normally a new assessment generation, not mutation under an old ID. Validation and
all financial gates still apply on replay. No new public administrative endpoint is
implemented by this proposal.

## 10. Retry policy and failure matrix

Proposed defaults are bounded operational choices for approval, not current configuration.
Use database leases/fencing for delayed work rather than a family of Kafka retry topics
in the first iteration; this avoids additional cross-topic ordering and redrive semantics.

| Condition                                                                 | Handling                                                                                                                                                  | Financial effect                                                     |
| ------------------------------------------------------------------------- | --------------------------------------------------------------------------------------------------------------------------------------------------------- | -------------------------------------------------------------------- |
| Broker down / outbox ack unknown                                          | Durable relay retry, jitter/circuit breaker, backlog admission limits and alerting; stable ID/body                                                        | None until a valid assessment is consumed; funding stays synchronous |
| Inference unavailable                                                     | Job retry up to deadline; final ERROR when evaluation cannot complete                                                                                     | PENDING, no approval                                                 |
| Assessment deadline expired                                               | Ignore stale result, schedule up to 3 total automatic generations, then TECHNICAL_HOLD and alert                                                          | PENDING, no journal                                                  |
| Model/policy not approved or inconsistent score                           | Quarantine/hold; never a default allow                                                                                                                    | None                                                                 |
| High risk / successful REVIEW_REQUIRED                                    | Hold for future authorized review; assessment must remain valid or be refreshed                                                                           | None until separately approved review and all posting gates          |
| SQL deadlock/serialization                                                | Preserve existing maximum 3 financial transaction attempts; all attempted changes roll back on failure                                                    | No partial posting                                                   |
| Continued transient posting failure with DB available                     | Commit inbox DEFERRED plus unique durable retry task; retry after 1s, 5s, 30s, 120s, 300s, then hold/alert; revalidate deadline/eligibility every attempt | At most one eventual posting                                         |
| Database unavailable                                                      | No offset commit and no assumed inbox save; pause affected partition with backoff, continue healthy partitions where safe                                 | No untracked approval/effect                                         |
| Invalid JSON/schema/key/correlation or ID reuse with changed body         | Commit sanitized quarantine/diagnostic publication intent, then offset; unknown payment IDs never create payments                                         | None                                                                 |
| Source funds exhausted, inactive referenced account, destination overflow | Existing durable business rejection after gated execution checks                                                                                          | REJECTED, no journal                                                 |
| Actor suspended/role changed or source ownership inconsistent             | ELIGIBILITY_HOLD; later repair/reassessment requires the original eligible actor/context                                                                  | PENDING, no privilege bypass                                         |
| Consumer crash/rebalance                                                  | DB receipt/job and fencing make redelivery safe; offsets only after durable outcome                                                                       | No duplicate posting                                                 |
| Ledger/invariant violation                                                | Roll back, hold and page operator; no retry-to-success that bypasses constraints                                                                          | No financial repair by ad-hoc balance SQL                            |

Each financial retry starts a fresh outer PostgreSQL transaction with the same inbox/event identity; never retry inside an aborted transaction. The three-attempt bound applies per invocation; the delayed-task budget is persisted across deliveries and cannot be reset by duplicate messages or HTTP replay.

DEFERRED is not APPLIED: its retry task and validated envelope must be committed with the
receipt so acknowledging Kafka cannot lose the job. Retry workers claim briefly, release
metadata leases before taking financial locks, then perform the same atomic inbox/result/
posting transition. Expired decisions need reassessment, not repeated posting attempts.
Technical exhaustion does not automatically turn into a business rejection or successful
assessment. Unknown/quarantined outcomes require operator investigation; no indefinite
hot retry loop and no destructive automatic deletion.

Monitor outbox age/backlog/leases, consumer lag, inbox conflicts, scoring latency and
error rate, oldest pending/review/held transfer, DLQ backlog, expired approvals, retry
exhaustion and financial reconciliation. Alerts must include safe IDs/codes, not token,
raw event contents or stack traces containing sensitive input. Kafka ack is transport
success; payment COMPLETED is financial success, independently verified by the ledger.

## 11. Application changes and controlled cutover

Preserve package-by-layer. Planned changes are in controller/service/repository/entity/
dto/mapper/config/security/exception/enums and the existing empty event layer; event
listeners are adapters that call services, not places to implement ledger arithmetic.

| Component                         | Required approved change                                                                                                                                                                                              |
| --------------------------------- | --------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Dependencies/config               | Add Boot-compatible Spring Kafka and Kafka Testcontainers; explicit topic/group/serializer/security settings and startup validation; no version override without compatibility tests                                  |
| PaymentAcceptance/TransferService | Atomically create payment, workflow, assessment request and request outbox. Async transfer POST/replay returns DTO without invoking synchronous posting. Preserve scope/hash/input/owner checks and 201/200 metadata. |
| LedgerPostingService              | Shared joining transaction core; strict internal assessed-transfer entry point; all new transfer posting gate checks; funding wrapper remains synchronous and authorized                                              |
| Repositories/entities             | Workflow/assessment/counter/inbox/task/quarantine entities, claims, semantic unique keys, immutable transport data and optimistic metadata versions                                                                   |
| Event layer                       | Explicit typed envelope/payload DTOs and schemas/validators; no JPA serialization or unsafe type-header deserialization                                                                                               |
| Publisher/listeners               | Fenced outbox relay, manual-offset result listener, durable deferred-work scheduler, sanitized DLQ delivery and audited redrive                                                                                       |
| Python service (Phase 7)          | Actual approved model/policy, Decimal input, private durable job/result store, transactional result outbox and credentials without financial database privileges                                                      |
| Frontend/docs/tests               | Preserve DTO schema/precision/markers, explain async PENDING/no reservation, update journeys to await actual assessed completion; optional richer progress requires a later explicit contract                         |

Cutover is a separate approval gate, not a feature flag that may be enabled opportunistically:

1. Expand new metadata columns as nullable first; do not publish incomplete envelopes.
   Upgrade every terminal-event writer, including funding, to allocate/store sequences and
   exact bytes. Drain old writers and briefly pause financial writes for final backfill/
   NOT NULL promotion if necessary; do not break a live old funding writer with new required
   columns. Zero-downtime schema bridging would need a separate reviewed migration design.
   Backfill historical event streams/envelopes,
   validate legacy data, and keep the new execution mode disabled. Do not activate the
   new transfer journal guard against unconverted legacy PENDING work accidentally.
2. Implement/test producer and consumers with synthetic fixtures only in test environments.
   Funding compatibility and all existing invariant tests must continue to pass.
3. Require a real healthy approved assessor/model/policy and recovery/monitoring readiness.
   If Phase 7 is unavailable, production async transfer activation stays disabled; no fake
   approval is deployed to keep a demo moving.
4. During an approved maintenance/drain boundary, pause transfer acceptance and stop/drain
   **all** old synchronous transfer executors. Inventory existing PENDING transfers; give
   each a real assessment workflow/request with its original payment/key/hash. No fresh
   financial execution for a legacy PENDING item is exempt from fraud assessment.
5. Activate database fraud/acceptance consistency guards and deploy only gate-aware transfer
   execution paths, then enable async acceptance and workers as one coordinated release.
   Funding business behavior stays synchronous; availability during the metadata
   migration/drain is a separately planned maintenance constraint, not a zero-downtime promise.
   Funding can remain available where compatible deployment capacity permits; never allow an old node
   to complete a new unassessed transfer. Mixed active posting modes are forbidden.
6. Verify zero unconverted pending transfers and zero unassessed new transfer journals,
   health, message flows and ledger/outbox/inbox reconciliation before resuming admission.
7. On rollback after cutover, pause transfers and repair/roll forward under the gate.
   Do not revert to an old synchronous binary or disable constraints while accepted sagas
   exist. Funding remains isolated from scoring behavior. Already completed immutable
   financial history is never replayed into a new transfer.

Current payment-enum compatibility avoids a new public REVIEW state but limits progress
visibility; this is intentional. Review APIs/audit UI remain Phase 8. No Kafka or database
writes are performed by this design milestone.

## 12. Acceptance tests required before runtime activation

- Upgrade V3 snapshots containing completed funding/transfers, rejected and legacy pending
  records; preserve historical IDs/payloads, initialize sequences and reject bypasses by
  old posting paths, direct SQL journals, missing workflows and mismatched assessments.
- New transfer acceptance commits PENDING+workflow+assessment+outbox or nothing; key replay
  returns one intent, conflicting input 409, ineligible/foreign actors retain existing
  denial behavior. Funding remains functional when Kafka/scoring is offline.
- Forged/unknown/outdated/expired/error/REVIEW_REQUIRED results cannot change balances.
  Fake model/policy versions, wrong hashes, keys, IDs/generations and conflicting result
  bytes are rejected/held. Successful assessment is always required for any new transfer.
- Crash relay before/after broker ack and before metadata update; concurrent claims/expired
  leases/stale senders; duplicate/out-of-order requests/results and offset-commit failures.
  Prove inbox+decision+ledger atomicity and canonical Python result deduplication.
- Kill consumers/DB/broker across each commit window; durable deferred jobs survive;
  deadlines and eligibility are rechecked after recovery; no receipt without effect/job.
- Concurrent spending and opposite-direction transfers retain UUID-ordered locks, bounded
  retries, exact money, no overdrafts and destination-overflow rejection.
- Verify exactly one correct terminal event and one matched journal per completion,
  none for rejection/pending journals, balanced entries, and zero liability/asset mismatch.
  **Update the old pending-no-outbox assertion:** pending async transfers now require
  request events but still prohibit financial postings. Do not weaken terminal checks.
- Preserve current frontend/API status/DTO tests. Async journey tests wait for actual
  test-assessor completion rather than assuming POST completion; no test-only allowlist
  or fixture assessor is usable in non-test startup configuration.
- Use real isolated Kafka/KRaft and PostgreSQL Testcontainers plus the current disposable
  full-stack runner, never development data/processes. Re-run all existing backend/frontend/
  HTTP/browser suites and add the new cases; counts will change when implementation exists.

## 13. Trade-offs and approval boundary

| Choice                                     | Benefit                                                                      | Cost / limitation                                                               |
| ------------------------------------------ | ---------------------------------------------------------------------------- | ------------------------------------------------------------------------------- |
| Existing API states plus separate workflow | Preserves current DTOs/frontend parsing and ledger constraints               | PENDING hides review vs technical hold; better UI is later contract work        |
| No reservations                            | Preserves current balance semantics and avoids hold accounting               | Approved risk does not guarantee funds; latency can change spending order       |
| DB inbox/outbox and risk-owned persistence | Durable replay/dedup across crash windows and nondeterministic model retries | More tables, jobs and operating procedures; at-least-once duplicates remain     |
| Payment-keyed topics                       | Saga locality and parallelism                                                | No per-account FIFO or cross-topic ordering; SQL locks remain essential         |
| Independent event sequence                 | Multiple requests/terminal events without abusing JPA version                | Forward uniqueness migration, historical envelopes and stream counters required |
| Holds on failure/high risk                 | Fail closed without confusing infrastructure failure with fraud rejection    | Pending payments can need intervention until Phase 8/recovery tools exist       |
| Coordinated cutover and DB gate            | Old paths cannot bypass successful assessment                                | Maintenance/drain work; rollback cannot simply restore synchronous execution    |

**Approval requested:** the topic/schema contract, unchanged public status model and
201/200 semantics, strict fraud gate/no synchronous fallback, independent event sequence,
durable inbox/job/outbox approach (including risk-owned persistence), no-reservation and
hold/review policy, proposed retry/deadline/retention defaults, and staged cutover. Changes
to these decisions should revise this document before implementation. This proposal is
ready for review; Phase 6.2–6.8 and Phase 7/8 runtime work are not authorized by drafting it.

### Design verification for 6.1

Checked current migrations, payment/funding acceptance/posting/authorization, outbox entity/
repository, REST/DTO contracts, frontend lifecycle parsing/recovery and prior test reports.
External implementation semantics were checked against the official Kafka, Spring Kafka
and PostgreSQL references linked above; linked versions explain behavior, not a chosen
broker/client release. Only Markdown/contract-example validation is appropriate to this
design-only change. No runtime tests are claimed for the proposed architecture.

## Milestone 6.6 implementation status

The [operating guide](event-pipeline-operations.md) records implemented observability,
secure management exposure and V7 audited repair. Operational redrive is a controlled
administrator application service, without a public HTTP endpoint. Outbox replay reuses
fenced relay state and preserves first acknowledgements; eligible same-byte quarantined
consumer repair joins the existing consumer transaction. Applied receipts, decision
bindings, fraud holds and retry budgets are never reset. Async admission remains disabled;
this milestone does not authorize cutover, a scorer or a full monitoring stack.
