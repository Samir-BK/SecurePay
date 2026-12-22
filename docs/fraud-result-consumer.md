# Fraud-result consumer — Milestone 6.5

**Current Phase 8 boundary:** the real Python assessor and audited human review
execution/API/UI are implemented. V9 creates canonical pending reviews/audits; V10 requires
immutable audit-linked execution authority without changing REVIEW_REQUIRED evidence.
Approval is not completion; all recovery respects current eligibility, deadlines, policy,
funds and fraud gates. See [Phase 8 completion](phase-8-completion.md),
[decision recovery](fraud-review-decisions.md) and [API](fraud-review-api.md).
Original Phase 6 design/checkpoints and their future-scope statements below are historical.
Default asynchronous admission remains disabled; no live policy/cutover is authorized.

**Milestone 7.9.1 update:** new requests/results use v2 contracts with immutable acceptance
balance snapshots and an echoed policy threshold. Historical v1 bytes/IDs are retained;
snapshot-less requests cannot authorize new posting and threshold equality requires review.
See [current event contracts and migration](payment-fraud-event-contracts.md). The v1 examples
and Phase 6 evidence below remain historical. Admission stays disabled. [Milestone 7.9.2](python-kafka-integration.md)
adds opt-in Python Kafka transport; [7.9.3 risk recovery](risk-failure-recovery.md) now adds
dedicated PostgreSQL persistence, retries and safe dead letters. Live cutover remains off.

**Historical Phase 6 checkpoint:** Phase 6 completion includes 6.6 observability/audited repair and 6.7 real HTTP/Kafka/
PostgreSQL verification. See [completion](phase-6-completion.md), [operations](event-pipeline-operations.md)
and [financial evidence](../backend/docs/event-driven-financial-integrity-review.md).
The consumer/admission defaults remain off; test results do not represent a real scorer.

Milestone 6.5 adds an opt-in Kafka result consumer, strict validation, transactional inbox,
immutable decision binding and bounded durable posting retries. It does not enable
asynchronous admission, change the database execution mode, install a scorer, seed policies
or manufacture approvals. Simulated funding and existing HTTP contracts remain unchanged.
Read the [architecture](event-driven-architecture.md), [async foundation](asynchronous-transfer-foundation.md)
and [outbox guide](outbox-publisher.md) together with this document.

## Controls and trust boundary

| Setting                                        | Default | Effect                                                                                                                           |
| ---------------------------------------------- | ------- | -------------------------------------------------------------------------------------------------------------------------------- |
| `FRAUD_CONSUMER_ENABLED`                       | `false` | Registers the result listener and bounded retry worker; requires Kafka infrastructure enabled                                    |
| `FRAUD_ALLOWED_REASON_CODES`                   | Empty   | Comma-separated, explicitly approved uppercase identifiers, each at most 64 characters. Empty accepts only an empty reason array |
| `securepay.fraud.consumer.concurrency`         | `3`     | Bounded listener concurrency, initially matching the three topic partitions                                                      |
| `securepay.fraud.consumer.retry-batch-size`    | `10`    | Maximum delayed claims per scheduler turn                                                                                        |
| `securepay.fraud.consumer.retry-poll-interval` | `1s`    | Retry worker fixed delay; claims have 30-second leases                                                                           |
| `securepay.fraud.consumer.retry-initial-delay` | `5s`    | Retry scheduler startup delay                                                                                                    |
| `TRANSFER_ASYNC_ENABLED`                       | `false` | Independent admission switch; consumption never changes it                                                                       |

`securepay.fraud.consumer.listener-auto-startup` defaults to true when the consumer is
registered; isolated tests turn it off to control delivery windows. Stopping only the
listener does not stop the retry worker. Disable the overall consumer flag to omit both.

No production activation or real database cutover was performed. Keep admission disabled
and the database SYNCHRONOUS until the separate readiness/cutover procedure is approved.
A real approved model/policy, durable risk-service result production, operating controls
and authenticated broker ACLs are still required. The payload's `producer` string is a
contract assertion, **not authentication**: broker authorization must restrict writes to
`securepay.fraud-assessments.v1` to the assessor principal. Local plaintext/test fixtures
are not a deployment security model. No raw JWT or fabricated SecurityContext is supplied
to the background posting core.

## Validation and correlation

The listener reads one raw byte-array value and a string payment UUID key from
`securepay.fraud-assessments.v1`. It does not deserialize Java classes/type headers or
trust actor/account/amount instructions from a message. The backend derives those facts
from the locked persisted payment.

`FraudResultValidator` checks the v1 envelope/payload, exact field sets, 64 KiB limit,
strict UTF-8/JSON, duplicate/trailing tokens, canonical UUIDs, topic/key/correlation,
producer/type/aggregate/version/sequence, request causation, bounded model/policy names,
lowercase SHA-256 values, outcome/error combinations, six-decimal score strings and up to
ten approved reason identifiers. Unknown fields and free-text/private fields are rejected.
Only ERROR may omit the actual model/digest; successful outcomes require both.

After financial locks, processing compares the assessment ID/generation, request event,
fingerprint, accepted payment version, policy and actual model/digest with the persisted
request snapshot. LOW_RISK cannot exceed the immutable policy threshold. A conservative
REVIEW_REQUIRED is never promoted merely because its score would permit low risk. Producer
timestamps cannot extend the backend/database deadline.

Malformed bytes are never retained in the inbox/job/DLQ/logs. Their durable quarantine
contains safe IDs where validated, source coordinates, hash and an allowlisted reason.
A malformed record without trustworthy IDs uses null IDs and a quarantine-UUID Kafka key.
Diagnostic publication is through the existing opt-in outbox relay, after its own commit.

## Atomic processing and acknowledgements

```mermaid
sequenceDiagram
    participant K as Kafka
    participant L as Result listener
    participant DB as PostgreSQL
    K->>L: Raw result (redelivery possible)
    L->>DB: Begin one business transaction
    L->>DB: Payment → sorted users → sorted accounts → assessment metadata
    L->>DB: Reserve inbox ID/hash + authoritative decision binding
    L->>DB: Persist assessment + joining posting + workflow + terminal outbox
    L->>DB: Final inbox outcome
    DB-->>L: Commit, including deferred integrity checks
    L->>K: Acknowledge offset
```

The shared ledger implementation now has MANDATORY internal entry points that join the
caller transaction. Authenticated API/funding wrappers retain their existing REQUIRES_NEW
boundaries. The internal path derives actor identity from the payment, acquires the same
ordered financial locks and refuses unassessed legacy work even before global cutover.
Reentrant locks during the shared posting call cover the same already-locked financial
rows; no new financial rows are locked after assessment metadata.

For valid LOW_RISK, assessment storage, approval consumption, fresh eligibility/funds/
overflow checks, balanced journal/entries, balances, terminal payment/workflow, terminal
outbox and APPLIED inbox receipt commit together. Existing business rejection likewise
commits its receipt and rejection event without a financial journal. An inbox/commit
failure rolls back the financial effect and assessment consumption as well as the receipt.
No Kafka/PostgreSQL distributed transaction or exactly-once transport is claimed.

The adapter acknowledges only after processing returns from that committed transaction,
or after a durable quarantine or receipt-plus-job transaction. If both processing and
safe persistence fail, it propagates the failure and acknowledges nothing. The listener
uses manual-immediate acknowledgement, no auto commit, read-committed raw consumption and
no topic auto creation. An unlimited, backoff-based error handler does not recover/skip
an untracked failure. Other assigned consumers can continue when safe.

Missing topics/broker outages are nonfatal at consumer startup, allowing HTTP/funding to
start and the listener to reconnect/wait. Topic provisioning stays explicit. Application
health alone does not establish consumer readiness. Invalid configuration still fails fast.
See [Spring error handling](https://docs.spring.io/spring-kafka/reference/kafka/annotation-error-handling.html)
and [listener containers](https://docs.spring.io/spring-kafka/reference/kafka/receiving-messages/message-listener-container.html).

## V6 persistence and deduplication

[V6](../backend/src/main/resources/db/migration/V6__fraud_consumer_inbox.sql) is forward-only;
V1–V5 remain unchanged.

- `consumer_inbox`: primary key `(consumer_name,event_id)`, original exact-body hash,
  known payment FK where applicable, original source coordinates and receive/process times.
  The logical identity is always `securepay-fraud-results-v1`, independent of instance ID
  or an operator's Kafka group replay. Committed outcomes are APPLIED, RECORDED, IGNORED,
  QUARANTINED and DEFERRED.
- PROCESSING is allowed only as a temporary row state inside the transaction. Deferred
  database checks prohibit committing an unfinished receipt. APPLIED requires the matching
  consumed assessment and terminal effect; RECORDED requires a durable assessment decision;
  DEFERRED requires matching durable job bytes and a decision binding.
- `fraud_result_bindings`: one immutable event ID/hash per assessment. This also reserves
  the first validated decision while its financial transaction is deferred, preventing a
  different result from winning during recovery. It supplements event-level deduplication.
- `consumer_retry_tasks`: immutable validated bytes/source receipt, unique logical event,
  persisted attempt budget, due time, stage, safe failure code and fencing lease. There is
  never an acknowledged DEFERRED receipt without work that survives restart.
- `message_quarantine` now supports Kafka-origin sanitized diagnostics in addition to
  producer poison. Source coordinates are unique; original malformed bodies and headers
  are not copied. The business outbox's non-null payment relationship is unchanged.
  Diagnostics route to the result `.dlq`; only approved diagnostic topics are allowed.
- Receipt/binding/job identities and terminal outcomes cannot be overwritten/deleted or
  truncated. There is no TTL-based deduplication expiry or unaudited reset/redrive API.

## Decisions and failures

| Input/state                                                                                               | Durable handling                                                               | Financial effect    |
| --------------------------------------------------------------------------------------------------------- | ------------------------------------------------------------------------------ | ------------------- |
| Same logical event ID and identical bytes                                                                 | Return the existing receipt; DEFERRED does not create/reset a job              | No repeat effect    |
| Same ID with changed bytes, another decision for an already bound assessment, or result ID used elsewhere | Sanitized CONFLICTING_EVENT quarantine; preserve the first receipt/result      | None                |
| Invalid schema/key/correlation, unknown payment or assessment                                             | Quarantine input; never create a payment or hold an unrelated healthy workflow | None                |
| Recognized obsolete snapshot                                                                              | IGNORED; do not alter the current healthy generation                           | None                |
| Current result expired or payment version stale                                                           | IGNORED plus TECHNICAL_HOLD                                                    | None                |
| REVIEW_REQUIRED, including conservative low-score review                                                  | Persist result and REVIEW_REQUIRED; public status remains PENDING              | None                |
| ERROR or current policy revoked/unavailable                                                               | Persist legitimate decision and TECHNICAL_HOLD                                 | None                |
| Original actor ineligible/source ownership inconsistent                                                   | ELIGIBILITY_HOLD after validated low-risk result                               | None                |
| Successful low-risk assessment and eligible/funded accounts                                               | Atomic posting or existing durable business rejection; inbox APPLIED           | At most one posting |

Only verified current failures may hold their workflow. Changed/stale/mismatched input
cannot use a diagnostic path to hold another saga. A recovery transaction cannot clear a
previous technical/review/eligibility hold merely to make posting succeed.

SQLSTATE 40P01/40001 permits at most three **fresh outer transaction attempts** per
invocation; retries never occur inside an aborted PostgreSQL transaction. Continued
posting unavailability, with database persistence available, commits DEFERRED plus its
unique job/decision binding. Delayed retries occur after 1, 5, 30, 120 and 300 seconds;
at most five delayed attempts are persisted. Exhaustion or an invariant failure holds
work for intervention instead of discarding it or editing balances.

The worker claims briefly, closes that claim transaction, then obtains financial locks
before checking/locking its task ownership. No task lease transaction waits for financial
locks. Takeover fences stale workers; attempts survive crashes and cannot reset through
redelivery or HTTP replay. A crash on the last leased attempt can spend the budget without
posting; recovery conservatively holds it. Deadlines/policy/eligibility are rechecked on
every attempt. No automatic new assessment generation, manual release or fake verdict is
introduced; expired/error assessments require later authorized reassessment.

## Verification commands

```sh
cd backend
./mvnw -Dtest=FraudResultConsumerIntegrationTest,FraudResultValidatorTest,FraudResultConsumerConfigurationTest test
./mvnw clean test
```

The fixtures use disposable PostgreSQL/Kafka, synthetic approved policy/model identifiers
and test-only result producers. Admission stays false and the DB mode stays SYNCHRONOUS;
prepared test workflows are individually gated. No production scorer or automatic approval
stub exists. Tests cover real consumption/offsets, rollback at effect/commit boundaries,
redelivery after lost offset acknowledgement, duplicate/concurrent/conflicting results,
review/error/stale/correlation behavior, safe DLQ publication, durable retry/exhaustion,
joining transaction guards, startup without a broker and unchanged financial/API regressions.

## Remaining limits

A real scorer/risk-owned durable result store, broker TLS/ACL deployment, automatic
assessment-generation advancement, review release/UI, production operator tooling, archive cleanup,
backlog admission controls, operational dashboards/alerts and production load/failover
qualification remain future work. V5 still fixes initial generation snapshots; this
milestone validates generation correlation but adds no reassessment scheduler. Local RF=1
cannot survive broker disk loss. Enabling this consumer is not authorization for a live
asynchronous payment cutover.

## Validation recorded on 2026-12-17

The final `./mvnw clean test` passed **451 tests**, with zero failures/errors/skips.
This includes **37 consumer integration cases**, **17 validator cases** and **11 consumer
configuration cases** added by 6.5; existing funding, transfer, API/HTTP, migration,
financial reconciliation and publisher regression suites also passed. V1–V5 remain
unchanged. No real development database, live cutover, production scorer or fake approval
was used. Documentation formatting, local-link targets and diff checks passed.
Frontend/browser suites were not rerun: default HTTP contracts and frontend are unchanged.

## Milestone 6.6 operational extension

[The operating guide](event-pipeline-operations.md) documents bounded consumer/duplicate/
retry/quarantine metrics, sanitized failure logs and audited same-byte repair of eligible
QUARANTINED receipts. APPLIED identities and workflow holds remain immutable; existing
retry tasks/budgets cannot be reset. Validation, atomic inbox/effect processing and the
DB fraud gate still apply. No public redrive endpoint or scorer is introduced.
