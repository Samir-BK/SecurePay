# Asynchronous transfer foundation — Milestone 6.4

**Milestone 7.9.1 update:** new requests/results use v2 contracts with immutable acceptance
balance snapshots and an echoed policy threshold. Historical v1 bytes/IDs are retained;
snapshot-less requests cannot authorize new posting and threshold equality requires review.
See [current event contracts and migration](payment-fraud-event-contracts.md). The v1 examples
and Phase 6 evidence below remain historical. Admission stays disabled. [Milestone 7.9.2](python-kafka-integration.md)
adds opt-in Python Kafka transport; [7.9.3 risk recovery](risk-failure-recovery.md) now adds
dedicated PostgreSQL persistence, retries and safe dead letters. Live cutover remains off.

**Current Phase 6 checkpoint:** Phase 6 is complete. Result validation/inbox, joining posting, bounded deferred recovery,
protected observability and audited redrive are now implemented. This guide retains the 6.4
foundation history; see [completion](phase-6-completion.md) and [consumer operations](fraud-result-consumer.md).
No real scorer or live cutover is supplied; admission stays disabled.

**Current checkpoint:** [Milestone 6.5](fraud-result-consumer.md) now implements opt-in
result consumption/inbox, joining posting and bounded deferred recovery. A real scorer
and live cutover remain absent; the descriptions below record the original 6.4 scope.

Milestone 6.4 adds persistence, atomic request acceptance and fraud-gated posting. It does
**not** add a fraud consumer, scorer, automatic approval or a live asynchronous cutover.
The default remains the existing synchronous transfer behavior. Administrator simulated
funding remains synchronous in every mode. See the [architecture design](event-driven-architecture.md)
and [outbox operating guide](outbox-publisher.md).

## Disabled by default and fail-closed cutover

There are two separate controls:

| Control                                                        | Initial value | Responsibility                                                                  |
| -------------------------------------------------------------- | ------------- | ------------------------------------------------------------------------------- |
| `TRANSFER_ASYNC_ENABLED` / `securepay.transfers.async-enabled` | `false`       | Application admission path; never overrides the database gate                   |
| `transfer_execution_control.mode`                              | `SYNCHRONOUS` | Durable, database-wide execution boundary                                       |
| `TRANSFER_FRAUD_POLICY_VERSION`                                | Empty         | Must name an explicitly approved catalog policy when async admission is enabled |
| `securepay.transfers.assessment-timeout`                       | `5m`          | Positive, at most five minutes; copied into an immutable assessment deadline    |

V5 seeds **no fraud policy**, verdict or fabricated approval. Setting an environment
flag alone cannot activate asynchronous admission: a database/application mode or active
policy mismatch returns the existing safe 503 without accepting a new payment. Empty
policy configuration with the application flag enabled fails startup.

A production cutover is **not performed by this milestone**. Wait for a real approved
Phase 7 scorer/policy, the 6.5 consumer and operating/recovery readiness. Then an explicitly
approved maintenance procedure must drain old executors, inventory/convert all legacy
PENDING transfers, select the approved database policy, switch the durable mode and deploy
consistent node configuration. The database transition takes payment/journal table locks
and rejects unconverted pending intents or an unapproved policy. It is intentionally
one-way: turning a node flag off does not restore synchronous execution or unlock pending
asynchronous payments. Repair/roll forward under the gate after cutover.

The preparation function `prepare_transfer_workflow(payment_id, policy_version, timeout_ms)`
can support an approved **offline** conversion of original legacy PENDING payments inside
a caller transaction. It retains payment ID/key/hash and creates a real assessment request,
not an approval. There is no automatic conversion worker, default policy, cutover endpoint
or permission for opportunistic production activation. Database policy/cutover operations
are trusted maintenance actions; deployment role separation remains required future hardening.

Before global cutover, existing synchronous payments remain authorized. A payment with a
workflow is always gated, even while the database is still in SYNCHRONOUS mode. After
cutover, **every new transfer journal and completion**, including old pending intents and
legacy service/SQL paths, requires the gate. There is no per-payment bypass/grandfather flag.
Previously committed, sealed completed journals remain valid history; they are not rescored.

## Acceptance and HTTP compatibility

For enabled, consistently configured asynchronous admission:

1. Authenticate from the existing JWT and check current active CUSTOMER eligibility and
   source ownership. Preserve exact amount validation and actor/type/key fingerprint scope.
2. In the existing REQUIRES_NEW acceptance transaction, insert the PENDING payment and
   its generation-1 workflow, assessment snapshot and PaymentRequested.v1 outbox event.
   PostgreSQL deferred consistency checks and cross-payment foreign keys require all of
   these records to commit together. Any request insert/commit failure rolls everything back.
3. Return the unchanged PaymentResponse: new acceptance **201 PENDING**, original Location
   and Idempotent-Replay metadata; matching replay **200** with the current DTO. No 202,
   new public status or workflow/policy exposure is introduced.
4. Replays retain current eligibility/ownership/hash checks. They create no new assessment
   or event and never invoke synchronous posting for a gated payment, even on a node whose
   flag has subsequently been disabled. A conflicting key still returns 409. GET/history
   contracts and financial recovery markers remain unchanged.
5. Acceptance performs no Kafka I/O, reserves no funds and does not wait for assessment.
   The existing opt-in relay publishes the durable request separately. Broker/consumer
   outages leave PENDING work; they do not justify a synchronous fallback or new key.

Synchronous funding keeps its existing ADMIN authorization, 201/200/rejection/recovery
behavior and system-asset debit/customer-liability credit. Funding creates no assessment
request and stays on the terminal-events topic. Default synchronous transfer tests keep
async admission disabled; no frontend timing change is activated by installation alone.

## V5 persistence and contracts

[V5](../backend/src/main/resources/db/migration/V5__fraud_gated_transfer_workflows.sql)
is forward-only; V1/V2/V3/V4 are unchanged. Plan a maintenance window: V5 locks payments
and outbox_events while installing the foundation. It does not silently convert old data.

- `fraud_policies`: immutable version/model/artifact digest/precise threshold, explicit
  approval and enabled/revoked audit state. No model or threshold is selected for production.
- `transfer_workflows`: payment ownership, immutable generation/current-assessment and
  request/model/policy/version/deadline snapshots; internal stage, applied assessment,
  retry/due/error metadata, timestamps and optimistic version. Public status stays one of
  PENDING/COMPLETED/REJECTED.
- `transfer_assessments`: unique `(payment_id,generation)`, original request event/hash,
  exact expected policy/model/version/deadline, unique result event, immutable verdict/
  model/score/hash/reasons/error and receive/consume timestamps. Scores use NUMERIC with
  0..1 and at most six fractional digits. There is no runtime result-ingestion endpoint.
- Composite, deferred FKs prevent cross-payment request/current/applied links. Request
  outbox rows have unique assessment links; terminal-event uniqueness remains intact.
  Identity/result/terminal metadata cannot be rewritten or deleted/truncated.
- The layer entities/repositories expose persisted metadata without serializing it through
  REST. `TransferWorkflowStore` joins the existing financial transaction for preparation,
  consumption and completion; it refuses mutation outside a transaction.
- V5 extends immutable outbox initialization for PaymentRequested.v1. It freezes the
  configured catalog/model, original fingerprint, exact two-decimal amount **string**,
  account UUIDs, assessment generation/deadline and stable event ID. The Kafka key remains
  payment UUID. No JWT, email, password, account number or idempotency key is included.
- Requests route only to `securepay.payment-requests.v1`; terminal outcomes remain on
  `securepay.payment-events.v1`. Historical terminal bytes/IDs are unchanged. Requests use
  independent stream sequences; an ordinary assessed completion is request sequence 1 /
  terminal sequence 2, without abusing JPA aggregate versions.
- New assessed terminal events bind causationId to the applied risk-result event. The
  existing strict validator and sanitized quarantine path now support request contracts
  and the corresponding request `.dlq`; acknowledgement/lease/retry guarantees are unchanged.

Only generation 1 is created now. Generation snapshots are immutable; audited reassessment
and generation advancement need a reviewed extension, not edits to an old request/verdict.
Reserved retry/review/hold stages do not imply those workers or review features exist.

## Gate, transaction boundaries and financial invariants

Posting still locks payment → users sorted by PostgreSQL UUID → accounts sorted by UUID,
then workflow/assessment/policy metadata. Eligibility, source ownership, account state,
currency, exact amount, funds and destination overflow are rechecked under those locks.

A gated posting must find the current LOW_RISK result, correct request fingerprint and
accepted version, matching approved catalog/model/digest, score at or below the persisted
policy threshold, valid deadline and a permitted workflow stage. REVIEW_REQUIRED, ERROR,
missing/mismatched/revoked/expired assessments and technical holds cannot post. An absent
result is not approval. Current authenticated posting/recovery helpers return PENDING
without financial effects when the gate is unsatisfied.

Within one posting transaction, consume the eligible assessment, post the balanced journal,
update both balances, complete or durably business-reject the payment, finish the workflow
and insert the terminal outbox event. Any failure rolls back approval consumption as well
as financial/outbox changes. A successful assessment does not guarantee available funds:
concurrent spending can produce the existing durable INSUFFICIENT_FUNDS rejection.

Deferred database triggers enforce the gate for new transfer journal insertion and terminal
transitions, as well as workflow/assessment/request consistency. They validate expiry and
policy eligibility again at commit and prohibit later retargeting/altering an authorization
used by settled history. Revoking a policy does not retroactively invalidate completed
history. Existing V3 reconciliation, sealed two-line journals, no overdrafts, terminal-state
immutability and one journal per payment remain enforced.

The database proves consistency of a persisted authorized result, not the honesty of a
model or a compromised schema owner. Synthetic successful results exist **only in isolated
test fixtures**. The production application does not seed or automatically manufacture them.
At the historical 6.4 boundary, the consumer still needed to authenticate/validate/correlate results and atomically deduplicate
its inbox with posting. Existing authenticated posting wrappers still use REQUIRES_NEW;
6.5 introduced the joining core before wrapping posting in an inbox transaction. A nested
REQUIRES_NEW call alone would not satisfy that atomicity requirement. Phase 6.5 now uses the MANDATORY joining core.

## Verification

```sh
cd backend
./mvnw -Dtest=AsyncTransferIntegrationTest,TransferWorkflowPropertiesTest test
./mvnw clean test
```

Tests use disposable PostgreSQL/Kafka and synthetic **test-only** approved catalog/results.
The async test resets only its own disposable schema between cases, keeping constraints
active. No development data/process is used, migrated, stopped or reconfigured.

Coverage includes HTTP 201/200/409/404/401 behavior, atomic request insertion rollback,
concurrent duplicate acceptance, exact small/maximum amounts, stable request publication,
no postings before approval, invalid/high/expired/revoked results, commit-time expiry,
direct SQL bypass, one-way cutover, legacy pending conversion, historical completed
payments, concurrent approved spending, durable business rejection and rollback of consumed
approval after terminal outbox failure. The default synchronous financial suite remains
part of the full run. See [PLAN.md](../PLAN.md) for the final recorded counts.

## Limitations and next milestone

Historical 6.4 limitations (consumer/inbox and bounded deferred recovery were added in 6.5): no scorer, generic PENDING recovery, reassessment,
review release/API, fund reservations, cancellation, production cutover or new frontend is
implemented. Policies/results must not be fabricated to make a pending demo finish. Keep
the flag false and database mode SYNCHRONOUS until the separate readiness/cutover gate.
Outbox delivery remains at least once; the implemented backend result consumer deduplicates
original IDs, and the future Phase 7 risk consumer must do the same for requests.
Public PENDING does not distinguish review from technical holds; existing reload/session
recovery limitations and deployment role separation remain.

### Validation recorded on 2026-12-17

The final `./mvnw clean test` passed **386 tests**, with zero failures/errors/skips,
including **23 async integration cases** and **3 configuration cases** added by 6.4.
All default financial, HTTP smoke and outbox publisher regressions passed. Earlier
migrations V1–V4 were preserved; no real developer data or live cutover was used.
Documentation formatting, local-link targets and final diff checks passed. Frontend/browser
suites were not rerun: default behavior, DTOs and frontend code are unchanged.
