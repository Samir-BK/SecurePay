# Python Kafka integration — Milestone 7.9.2

**Current 7.9.3 checkpoint:** [durable recovery](risk-failure-recovery.md) now requires
separate risk PostgreSQL for enabled transport. It adds persisted first results, fenced
outbox delivery, durable bounded retries, safe DLQ and audited intervention. Admission
remains disabled. The original 7.9.2 evidence below is historical; current failure and
storage behavior is described in the recovery guide.

The fraud service can now consume v2 payment requests and publish v2 assessments using
`confluent-kafka==2.16.1` (the tested wheel bundles librdkafka 2.16.0). Transport is opt-in
and **disabled by default**. It does not enable Java asynchronous admission, seed a policy,
change a payment API or write financial data. The verified model is loaded once per
application process using the existing SHA-pinned startup loader. MLflow remains outside runtime.

The original 7.9.2 implementation was fail-stop. Current 7.9.3 adds risk-owned durable
results, bounded retries, safe dead letters and audited recovery. No live cutover is approved here.

## Flow and code

```text
PostgreSQL payment acceptance + frozen request outbox
  → existing backend relay → securepay.payment-requests.v1
  → Python validation + pinned calibrated Random Forest
  → securepay.fraud-assessments.v1
  → existing backend inbox + fraud gates + fresh checks + ledger posting
```

Both topics retain their existing names; payloads are explicit v2 contracts. See the
[JSON contracts](payment-fraud-event-contracts.md). The Python implementation is:

| File                                 | Responsibility                                                                                           |
| ------------------------------------ | -------------------------------------------------------------------------------------------------------- |
| `ai-service/app/kafka/config.py`     | Validated opt-in settings, bounded client configuration and sanitized diagnostics                        |
| `ai-service/app/kafka/processor.py`  | V2 validation, model/policy binding, eligibility/expiry checks, inference and deterministic result bytes |
| `ai-service/app/kafka/producer.py`   | Idempotent publication and bounded wait for a successful delivery callback                               |
| `ai-service/app/kafka/consumer.py`   | Single-threaded processing, explicit synchronous offsets, ownership/readiness and shutdown               |
| `ai-service/app/kafka/errors.py`     | Fixed failure codes without sensitive record/configuration details                                       |
| `ai-service/securepay_fraud/main.py` | Existing model startup, optional worker lifecycle and health/readiness endpoints                         |

`securepay_fraud.events`, `Settings`, `load_trusted_model` and `Predictor` are reused.
The processor requires the exact topic/key and v2 schema, all explicit balance snapshots,
model version/digest and the configured 0.25 threshold. It rejects expired requests before
and after inference, rejects `amount > sender_balance`, and never supplies missing balances.
It preserves payment/assessment/request IDs, generation, fingerprint and accepted version.
Only `predict_proba` class-1 probability is used. Money stays Decimal until the existing
model-feature conversion; Python never calculates or updates financial balances.

Probabilities are encoded conservatively upward to six decimal places. Any wire score at
or above `0.250000` is `REVIEW_REQUIRED`; a near-boundary low score may be escalated to
review, never the reverse. Only successful assessments are published by this foundation.
Unsupported requests and transient failures do not manufacture a fallback LOW_RISK or a
transient ERROR verdict that could change the first bound result on restart.

## Delivery, offsets and identity

The worker polls **one record at a time**:

1. Validate routing, contract, model, policy, deadline and supported features; infer.
2. Publish the compatible assessment with the original payment UUID key.
3. Wait for the producer delivery callback to confirm success under `acks=all`.
4. Commit only `TopicPartition(request_topic, partition, offset + 1)` synchronously;
   check the returned partition, offset and error before polling another record.

Both `enable.auto.commit` and `enable.auto.offset.store` are false. Closing the consumer,
rebalance and assignment-loss callbacks never commit fetched positions. A failed record
halts the whole worker without polling later records; it cannot advance a different
partition's prefetched positions. Group-generation fencing protects synchronous commits
if ownership is lost. No application-level publication retry loop duplicates librdkafka's
bounded internal retry handling.

Producer idempotence is enabled, `acks=all`, positive delivery reports enabled and at most
one request is in flight. Enqueuing, a successful `produce()` return or an empty flush queue
is **not** proof of delivery. Negative acknowledgements, buffer errors, timeout/uncertainty
and unconfirmed commits leave that request uncommitted. A result may nevertheless already
have reached Kafka; this is why replay identity matters.

The result event UUID is UUIDv5 under namespace `b9b8c6b0-6aa6-4b13-87b4-495207eac534`,
using `v2:{paymentId}:{assessmentId}:{assessmentGeneration}:{requestEventId}`. The incoming
assessment UUID remains unchanged. This identity does not include Kafka offset/partition,
wall-clock time, process identity or a newly generated random ID. Redelivery of identical
requests reconstructs canonical JSON bytes (sorted keys, compact UTF-8, no float fields).
`occurredAt` is the original request's **logical snapshot-time anchor**, not a claim about
physical inference completion time. Backend freshness continues to use its database clock,
immutable deadline and actual receipt time; the producer timestamp never authorizes posting.

This is **at-least-once**, not exactly-once transport or an atomic input/output transaction.
A crash after delivery and before offset commit can publish a duplicate. With the same
pinned artifact/runtime and input, IDs and result bytes remain identical for backend inbox
deduplication. Model/policy mismatch stops processing instead of rewriting an assessment.
The 7.9.3 risk PostgreSQL store now freezes the first result before publication; replay
reads those original bytes instead of recomputing under another model/runtime. Expired or
ineligible unassessed work requires upstream controlled reassessment; there is no deadline rewrite.

## Configuration and running

Follow the [inference setup](../ai-service/README.md) to install Python 3.12 dependencies
and explicitly configure the trusted model artifact and digest. Existing topics must be
provisioned using the [Kafka setup](kafka-local-setup.md); Python never auto-creates topics.
Then, from `ai-service/`, explicitly enable transport for the chosen test environment:

```sh
export FRAUD_KAFKA_ENABLED=true
export FRAUD_KAFKA_BOOTSTRAP_SERVERS=localhost:9092
export FRAUD_KAFKA_GROUP_ID=securepay-fraud-assessor-v2
python -m uvicorn securepay_fraud.main:app --host 127.0.0.1 --port 8001
```

Use a free HTTP port. The service does not automatically load `.env` files. Use one Uvicorn
worker initially; every process loads its own model and creates its own Kafka consumer.
Do not enable Java transfer admission as part of this setup. Enabling this Python flag
alone cannot change the database cutover, create requests or approve ledger posting.

| Environment variable                                     | Default / rule                                                                             |
| -------------------------------------------------------- | ------------------------------------------------------------------------------------------ |
| `FRAUD_KAFKA_ENABLED`                                    | `false`; accepts explicit `true`/`false` only                                              |
| `FRAUD_KAFKA_BOOTSTRAP_SERVERS`                          | Required when enabled; no implicit development broker                                      |
| `FRAUD_KAFKA_GROUP_ID`                                   | `securepay-fraud-assessor-v2`; preserve on restart; distinct from the backend result group |
| `FRAUD_KAFKA_CLIENT_ID`                                  | `securepay-fraud-assessor`                                                                 |
| `FRAUD_KAFKA_SECURITY_PROTOCOL`                          | `PLAINTEXT` for local tests; `SSL` / `SASL_SSL` supported                                  |
| `FRAUD_KAFKA_SSL_CA_LOCATION`                            | Optional trusted CA file/directory for TLS                                                 |
| `FRAUD_KAFKA_SASL_MECHANISM`                             | `SCRAM-SHA-512`; `SCRAM-SHA-256` / `PLAIN` supported over SASL_SSL                         |
| `FRAUD_KAFKA_SASL_USERNAME`, `FRAUD_KAFKA_SASL_PASSWORD` | Required together for SASL_SSL; hidden from repr/logging                                   |
| `FRAUD_KAFKA_METADATA_TIMEOUT_SECONDS`                   | `3`, bounded 0.1–10                                                                        |
| `FRAUD_KAFKA_METADATA_INTERVAL_SECONDS`                  | `5`, bounded 0.1–30                                                                        |
| `FRAUD_KAFKA_DELIVERY_TIMEOUT_SECONDS`                   | `10`, bounded 1–30                                                                         |
| `FRAUD_KAFKA_PROCESSING_TIMEOUT_SECONDS`                 | `120`, bounded 2–180, must exceed delivery timeout + 1                                     |
| `FRAUD_KAFKA_SHUTDOWN_TIMEOUT_SECONDS`                   | `30`, bounded 3–90, must exceed delivery + metadata timeout + 2                            |
| `FRAUD_KAFKA_POLL_TIMEOUT_SECONDS`                       | `0.25`, bounded 0.05–1                                                                     |

Broker ACLs must restrict request production to the trusted backend relay and result
production to the assessor. Metadata readiness does not certify write ACLs or production
replication/ISR durability. TLS/SASL wiring exists, but authenticated/TLS cluster qualification
is not part of this local PLAINTEXT milestone. Credentials remain environment-only.

## Readiness, failure and shutdown

`GET /health` remains liveness-only (200). With Kafka disabled, `GET /ready` requires only
the verified/warmed model. With Kafka enabled it also requires a live worker, validated
request/result topic metadata, current partition assignment and recent connection checks.
Startup, no assignment, stale progress, processing/publication/commit failure and shutdown
report 503. Diagnostics use fixed codes rather than raw records, exceptions or credentials.

Broker checks run in the Kafka thread; HTTP readiness reads cached state. A worker failure
is latched: repair the cause and restart using the **same consumer group**, original request,
model and policy. Do not reset offsets, switch groups to bypass a bad record, rewrite its
identity or replace an uncertain payment with a new financial intent. Legacy v1, malformed,
expired and unsupported records now get durable safe DLQ handling. Their input can commit
only after confirmed disposition, then the worker halts unready for intervention. An
existing unconfirmed assessment stays held, never converted into a substitute dead letter.

Shutdown signals the worker, stops new processing, suppresses commits for interrupted work,
closes the consumer with auto commits disabled and drains the bounded producer queue.
Model readiness reads a thread-safe availability event rather than waiting behind the
inference lock. The HTTP shutdown lifecycle waits outside the event loop. There is a bounded join timeout; native
model inference cannot be forcibly interrupted. If it outlives shutdown, the daemon worker
stays unready and checks the stop signal before later publication/commit. Hard process-kill,
HA, arbitrary rebalance and long-running inference qualification remain future work.

## Tests and observed evidence

From `ai-service/`, after `python -m pip install -r requirements-dev.txt`:

```sh
python -m pytest -q                         # Unit tests; integration marker excluded by default
python -m pytest -q -m integration          # Explicit real Kafka tests; local Docker required
python -m pytest -q -m 'integration or not integration'  # Combined run
```

Integration tests use the current local Docker context (`DOCKER_HOST` is honored), unused
localhost ports and random-labelled `apache/kafka:4.4.0` containers. They provision only
their own topics and remove their own containers/volumes; development brokers/data are not
used. Docker unavailable means a test error, not a silently skipped broker test. Docker SDK
7.2.0 is a development-only pinned dependency. Ordinary unit tests never inherit a developer's
Kafka opt-in flag and need no running broker.

Verified checks include successful low/review inference, exact-byte redelivery after a
confirmed output and injected input-commit failure, duplicate request records at different
offsets, stopping at an invalid earlier record, real broker size-limit rejection followed
by explicit same-group restart, and readiness/lifecycle behavior during an owned broker pause.
The existing SHA-pinned version 1.0.0 model also passed a separate disposable Kafka smoke:
LOW_RISK at `0.000000`, REVIEW_REQUIRED at `0.982652` (conservatively rounded upward),
both outputs delivered and input offset 2 confirmed, with no MLflow imports or retraining.
Final combined verification passed **252 tests: 245 unit and 7 real Kafka**, with zero
failures/errors/skips or warnings. See [PLAN](../PLAN.md) for commands/evidence; the 7.9.1 backend result is prior evidence,
not a fresh backend regression run for this Python-only milestone.

Reference: [Confluent Python client API](https://docs.confluent.io/platform/current/clients/confluent-kafka-python/html/index.html)
and [librdkafka configuration](https://github.com/confluentinc/librdkafka/blob/master/CONFIGURATION.md).

## Real-model end-to-end qualification

The [Phase 7 integration review](phase-7-integration-review.md) records the current
disposable Spring HTTP/Kafka/containerized-model and asynchronous browser evidence,
including cross-service financial reconciliation. It supplements the transport/storage
regressions without enabling default admission or supplying a live policy seed.
