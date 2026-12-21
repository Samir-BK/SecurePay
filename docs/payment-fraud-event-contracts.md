# Payment and fraud event contracts — Milestone 7.9.1

**7.9.3 update:** [risk-owned PostgreSQL recovery](risk-failure-recovery.md) now persists
original assessment bytes before publication, freezes event/hash identities and supplies
safe request dead letters. Business v2 schemas and backend financial behavior are unchanged;
Python never accesses the financial database and admission stays disabled.

**7.9.2 update:** [opt-in Python Kafka transport](python-kafka-integration.md) now implements
these unchanged v2 schemas. It uses deterministic result identity/bytes and the request's
logical timestamp anchor; asynchronous admission remains disabled. The original 7.9.1
scope/evidence below is historical; durable results/recovery remain future work.

This milestone supplies immutable pre-execution model features and compatible Java/Python
contracts. It does not install a Python Kafka consumer/producer, provision a fraud policy,
change public payment DTOs or enable asynchronous admission. Application admission remains
`false`, the initial database mode remains `SYNCHRONOUS`, and simulated funding stays synchronous.
The offline training pipeline and internal model-loading foundation exist; there is still
no connected Python assessment service or approved live cutover.

## Versions and routing

| Contract              | Event type                    | Schema | Topic                            | Kafka key              |
| --------------------- | ----------------------------- | ------ | -------------------------------- | ---------------------- |
| Payment requested     | `PaymentRequested.v2`         | `2`    | `securepay.payment-requests.v1`  | canonical payment UUID |
| Fraud assessed        | `FraudAssessmentCompleted.v2` | `2`    | `securepay.fraud-assessments.v1` | canonical payment UUID |
| Legacy request/result | existing `.v1` event types    | `1`    | same existing topics             | unchanged              |

Topic names retain their existing transport namespace. The envelope's event type and
schema version select the wire contract; this change does not add topics or move old events.
Java retains v1 transport/parsing for historical compatibility. Python's `parse_event`
explicitly rejects v1 and unknown versions: v1 has no trusted balance snapshots or echoed
threshold. No runtime substitutes zero, fetches current balances to reconstruct old features,
or silently upgrades an old request. Snapshot-less legacy pending assessments cannot produce
new automatic posting; existing terminal v1 financial history remains valid. Reassessment
and operator-led legacy conversion are not implemented here.

Existing event IDs, bytes, hashes, sequences, acknowledgements and assessment/request links
are preserved. Each new assessment has one v2 request UUID; relay retries/redrive reuse its
original immutable bytes. HTTP idempotent replay returns the original payment and does not
recapture snapshots or create an event. The 7.9.2 producer deterministically reuses result IDs and bytes under the pinned runtime;
durable result persistence remains future 7.9.3 work.

## Consistent acceptance snapshots

Forward-only [V8](../backend/src/main/resources/db/migration/V8__versioned_assessment_balance_snapshots.sql)
adds `request_schema_version`, `sender_balance_snapshot`, `recipient_balance_snapshot` and
`result_threshold` to `transfer_assessments`. Existing rows retain v1 with NULL snapshots;
there is no fabricated backfill. Applied V1–V7 are unchanged.

`PaymentAcceptance` still commits payment intent independently using `REQUIRES_NEW`.
In async mode its existing `TransferWorkflowStore.prepare` joins that transaction.
The database locks both accounts `FOR SHARE` in PostgreSQL UUID order before reading
either balance, then stores both snapshots when inserting the assessment. Concurrent
posting/funding requires exclusive account locks, so it cannot change either balance
while the pair is captured and accepted. The workflow, assessment and frozen outbox
request commit or roll back with the payment. Database request-payload binding and
immutability guards protect these values; the relay never rereads live balances.

The amount is the immutable accepted payment amount. `senderBalance` and `recipientBalance`
are balances observed before execution, not balances after a simulated transfer, current
read-model balances, reservations or a promise of sufficient funds later. The event's
`occurredAt` describes request creation. Snapshots introduce no fund holds. Existing
payment → ordered users → ordered accounts posting locks and posting-time eligibility,
funds and overflow checks remain authoritative.

## Exact wire values and correlation

Amounts and balances are canonical decimal **strings**, exactly two fractional digits,
nonnegative and bounded by `99999999999999999.99`; amount must be positive. Account IDs
are UUIDs, not account numbers. The selected model's exact feature order is
`amount`, `sender_balance`, `recipient_balance`; adapters map the camel-case wire names
explicitly. Monetary parsing uses BigDecimal/Decimal. Only the model feature boundary
uses floating point; no balance arithmetic is performed in Python.

Probabilities and thresholds are canonical decimal strings with exactly six fractional
digits in `[0,1]`, retaining existing database score precision. The deployed model policy
is `0.250000`. Catalog policies/model digests remain explicitly approved configuration,
not seeded values; synthetic tests can use separate test policies. The 7.9.2 processor verifies requested model version/digest and threshold against its
configured trusted model before scoring; a mismatch halts processing without a fallback.

`events.wire_probability` rounds a raw score **up** to six places. Never round a score
down to manufacture a low-risk result. A serialized score at or above threshold must be
`REVIEW_REQUIRED`; conservative quantization may escalate a near-boundary low score to
review. Both Java and Python reject a `LOW_RISK` result whose wire score is equal to or
above its threshold. The backend additionally matches the echoed threshold to its immutable
catalog and stores it with the first result; the database fraud gate enforces strict `<`.

The selected notebook methodology filters to TRANSFER and then `amount <= sender_balance`.
A request outside that domain is still representable for durable payment/recovery purposes,
but cannot receive automatic low-risk approval. Python refuses model feature extraction
and prediction for that domain; the Java consumer refuses a low-risk result for it, and the
database independently prevents posting. A future adapter can report `ERROR` with
`FEATURE_UNAVAILABLE` and a NULL probability, or route a genuine review outcome; it must
not invent a score. Subsequent depletion of an initially eligible account is different:
fresh posting checks can still durably reject it for insufficient funds.

Correlation requires payment/correlation/aggregate IDs, request event causation, assessment
ID and generation, canonical request fingerprint, accepted payment version, policy and
model identity. Public actor identity, credentials, JWTs, account-holder names and idempotency
keys are absent. Java retains exact-byte inbox deduplication, first-result binding,
rollback/recovery, current eligibility/funds rechecks and commit-before-acknowledgement.
Headers or producer timestamps never authorize financial execution.

## Final JSON contracts

These examples are shared executable fixtures, not a seeded policy or production verdict.
The same fixture bytes are validated in Java and Python tests.

### Payment requested v2

```json
{
  "eventId": "33333333-3333-4333-8333-333333333333",
  "eventType": "PaymentRequested.v2",
  "schemaVersion": 2,
  "producer": "securepay-backend",
  "occurredAt": "2026-12-20T12:00:00Z",
  "paymentId": "11111111-1111-4111-8111-111111111111",
  "correlationId": "11111111-1111-4111-8111-111111111111",
  "causationId": null,
  "aggregateType": "PAYMENT",
  "aggregateId": "11111111-1111-4111-8111-111111111111",
  "aggregateVersion": 0,
  "sequence": 1,
  "payload": {
    "paymentType": "TRANSFER",
    "sourceAccountId": "44444444-4444-4444-8444-444444444444",
    "destinationAccountId": "55555555-5555-4555-8555-555555555555",
    "amount": "10.25",
    "senderBalance": "100.00",
    "recipientBalance": "20.00",
    "currency": "EUR",
    "requestFingerprint": "abababababababababababababababababababababababababababababababab",
    "acceptedPaymentVersion": 0,
    "assessmentId": "22222222-2222-4222-8222-222222222222",
    "assessmentGeneration": 1,
    "policyVersion": "rf-isotonic-025-v1",
    "expectedModelVersion": "1.0.0",
    "expectedModelDigest": "d41ae85a1fd765b2e4381cac3f3610045e62d6fb0de452cb1b4e7864613be747",
    "threshold": "0.250000",
    "assessmentDeadline": "2026-12-20T12:05:00Z"
  }
}
```

### Fraud assessed v2

```json
{
  "eventId": "66666666-6666-4666-8666-666666666666",
  "eventType": "FraudAssessmentCompleted.v2",
  "schemaVersion": 2,
  "producer": "securepay-fraud",
  "occurredAt": "2026-12-20T12:00:01Z",
  "paymentId": "11111111-1111-4111-8111-111111111111",
  "correlationId": "11111111-1111-4111-8111-111111111111",
  "causationId": "33333333-3333-4333-8333-333333333333",
  "aggregateType": "FRAUD_ASSESSMENT",
  "aggregateId": "22222222-2222-4222-8222-222222222222",
  "aggregateVersion": 1,
  "sequence": 1,
  "payload": {
    "assessmentId": "22222222-2222-4222-8222-222222222222",
    "assessmentGeneration": 1,
    "requestFingerprint": "abababababababababababababababababababababababababababababababab",
    "acceptedPaymentVersion": 0,
    "policyVersion": "rf-isotonic-025-v1",
    "modelVersion": "1.0.0",
    "modelDigest": "d41ae85a1fd765b2e4381cac3f3610045e62d6fb0de452cb1b4e7864613be747",
    "outcome": "LOW_RISK",
    "riskScore": "0.100000",
    "threshold": "0.250000",
    "reasonCodes": [],
    "errorCode": null
  }
}
```

For `REVIEW_REQUIRED`, retain the actual score and model identity; a low score may still
require review and must not override an existing hold. For `ERROR`, `riskScore` is NULL,
`errorCode` is one of `MODEL_UNAVAILABLE`, `FEATURE_UNAVAILABLE`, `EVALUATION_FAILED`;
model version/digest must either both be present or both NULL. `threshold` remains the
request's policy threshold. All fields are required, including explicit NULLs and
`reasonCodes`; unknown fields are rejected. Reason codes must also satisfy the backend's
configured allowlist (empty by default). Never include raw exception text or personal data.

## Implementation and verification

- Java strict request/result validators accept explicit v2 contracts, preserve v1 inspection
  and reject missing snapshots, wrong versions, coercive money, duplicate keys and trailing JSON.
- `FraudInboxRepository` correlates request schema and model eligibility, and persists the
  echoed threshold; `FraudResultService` rejects version/policy/eligibility conflicts.
- Python [events.py](../ai-service/securepay_fraud/events.py) provides strict Pydantic schemas,
  bounded UTF-8/duplicate-safe parsing, request/result binding and conservative probability
  encoding. The existing predictor now rejects unsupported training-domain inputs before
  calling `predict_proba` without poisoning a healthy model.
- Shared [request](../backend/src/test/resources/contracts/payment-requested-v2.json) and
  [assessment](../backend/src/test/resources/contracts/fraud-assessed-v2.json) JSON fixtures
  are test-only examples. PostgreSQL/Kafka integration tests cover publication, stable replay,
  atomic rollback, immutable/maximum-precision snapshots, concurrent funding exclusion,
  legacy upgrade and blocked low-risk approvals outside eligibility or at the threshold.

From `ai-service/`: `python -m pytest -q`. From `backend/`: `./mvnw test`.
Targeted backend classes are `EventContractsV2Test`, `FraudResultValidatorTest`,
`TerminalEventValidatorTest`, `AsyncTransferIntegrationTest`,
`FraudResultConsumerIntegrationTest` and `AssessmentContractUpgradeIntegrationTest`.
Tests own disposable PostgreSQL/Kafka resources; no development database or live cutover is used.
Final observed verification: **532 backend tests** (42 classes) and **187 Python tests**,
zero failures/errors/skips, with Python emitting no warnings. See [PLAN](../PLAN.md)
for commands/evidence and the [inference setup](../ai-service/README.md).

## Remaining boundaries

7.9.2 adds an opt-in fail-stop Python Kafka loop. There is no durable result store/outbox or comprehensive retry/rebalance recovery,
risk-owned persistence, reassessment generation advancement, review release or approved
policy/cutover. V8 requires a coordinated migration lock window. Deploy the migration and
compatible backend validators together; older running nodes do not understand v2 requests.
A future scorer deployment must establish trusted broker ACLs, producer identity and model
configuration, and qualify recovery and capacity before admission is enabled. Synthetic
PaySim validation is not real-world banking-model assurance. Frontend/API contracts and
synchronous funding behavior are unchanged.
