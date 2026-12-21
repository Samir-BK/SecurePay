# Durable risk assessment recovery — Milestone 7.9.3

Python Kafka transport remains opt-in and off by default. Java asynchronous admission,
policies, public APIs and financial database behavior are unchanged. This milestone adds
a **separate risk PostgreSQL database**, durable idempotency, bounded recovery and safe
request dead letters. Python never writes balances, journals, financial payment states or
backend assessment approvals. The verified model/notebooks are not retrained or modified.

## Durable transaction boundaries

1. Bind an unambiguous event UUID to the exact input body/key SHA-256 values, including
   malformed inputs. Only hashes/pointers are kept for invalid input; never its raw body.
2. For valid v2 input, atomically register the immutable original request and correlation.
   Reserve an evaluation attempt and fenced lease in a committed transaction **before**
   inference, so process death cannot reset the counter.
3. Lock the request for inference, verify ownership/freshness, then atomically insert the
   first assessment, its exact serialized bytes/hash and its pending outbox delivery.
   No Kafka send occurs in this transaction. Concurrent copies wait; they do not rescore.
4. Claim delivery with a bounded, fenced lease and a durable publication attempt. Publish
   **outside** the transaction, using the existing idempotent producer and `acks=all`.
5. After a successful delivery callback, persist the first-confirmed-delivery timestamp.
   Only then may the consumer synchronously commit that input record's explicit next offset.

The first assessment is immutable. Every replay looks up durable state **before** checking
the current model version, current clock or re-running inference. A new model deployment
therefore cannot replace a stored LOW_RISK or REVIEW_REQUIRED result. The original model
version/digest, probability, threshold, event identity and exact result bytes are reused.
Already-confirmed output can acknowledge an identical duplicate without republishing.

A crash before assessment persistence leaves no publishable verdict; the reserved attempt
survives and its lease can expire. A crash after persistence resumes the outbox. A crash
or database failure after Kafka acknowledgement but before the delivery marker can produce
an exact-byte duplicate. Once the marker commits, source redelivery does not republish.
This is **at-least-once**, not a Kafka/PostgreSQL distributed transaction or exactly-once
transport. Existing backend inbox/first-result binding and fraud gates still own financial
idempotency, freshness, eligibility, funds, locking and posting.

## Risk database and credentials

Use a dedicated database named `securepay_risk` (or a name with that prefix), with distinct
`securepay_risk_app` and `securepay_risk_migrator` roles (suffixes permitted). A separate
PostgreSQL instance is recommended for the clearest local isolation. Do not reuse Java's
database, role, password or environment settings. The application rejects superuser,
create-database/create-role, replication/bypass-RLS privileges and inherited role membership;
it requires the correct service marker, runtime role and schema checksums. It refuses
any database containing known financial tables, before risk DML.

Provision roles/database on the **chosen dedicated risk server**, using an authorized
administrator. Example interactive `psql` commands (passwords are entered privately):

```sql
CREATE ROLE securepay_risk_migrator LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS;
\password securepay_risk_migrator
CREATE ROLE securepay_risk_app LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS;
\password securepay_risk_app
CREATE DATABASE securepay_risk OWNER securepay_risk_migrator;
REVOKE ALL ON DATABASE securepay_risk FROM PUBLIC;
GRANT CONNECT ON DATABASE securepay_risk TO securepay_risk_app, securepay_risk_migrator;
```

Network and PostgreSQL authentication rules should restrict each role to the risk database.
The application role receives only schema usage, reads, required inserts and updates; it
cannot migrate, delete immutable history, change retry limits or write intervention audit.
Management credentials are for short-lived CLI use only: **do not give them to the running
service**. Do not change permissions or data in an existing development financial database
as part of this setup. No Compose or backend Flyway migration was changed.

Configure the application connection explicitly, from `ai-service/`:

```sh
export FRAUD_DB_HOST=127.0.0.1
export FRAUD_DB_PORT=55433  # example dedicated risk server; choose your actual port
export FRAUD_DB_DATABASE=securepay_risk
export FRAUD_DB_USER=securepay_risk_app
# Supply FRAUD_DB_PASSWORD privately through the environment/secret manager.
export FRAUD_DB_SSLMODE=disable  # isolated local server only; default is verify-full
```

For remote deployments use trusted TLS (`verify-full` default), `FRAUD_DB_SSLROOTCERT` when
needed, and appropriately restricted credentials. Passwords are hidden from repr/errors.
There is no shared/default financial DSN or automatic SQLite/in-memory fallback.

## Versioned migrations

Install `psycopg[binary]==3.3.4` with the existing runtime requirements. Before enabling
Kafka, supply the distinct management credentials privately, then run:

```sh
# Supply FRAUD_DB_MIGRATION_USER=securepay_risk_migrator and
# FRAUD_DB_MIGRATION_PASSWORD privately for this command only.
python -m app.storage.migrate
# Remove management credentials from the environment before launching the service.
```

The CLI refuses a nonempty unrelated database and serializes migration using a database
advisory lock. Applied names/checksums are immutable; schema evolution is forward-only.
Runtime startup only validates the schema; application credentials never auto-create it.
The migration files must be shipped with the application. An old binary rejects a newer
schema rather than running with guessed persistence semantics.

[Risk V1](../ai-service/app/storage/migrations/V1__risk_assessments_and_delivery.sql) is
independent of backend Flyway V1–V8. Its `risk` schema contains:

| Table                                   | Purpose                                                                                                                          |
| --------------------------------------- | -------------------------------------------------------------------------------------------------------------------------------- |
| `service_identity`, `schema_migrations` | Dedicated service/role marker and immutable version/checksum history                                                             |
| `input_identities`                      | Immutable first-seen event/body/key hash bindings, including malformed inputs                                                    |
| `requests`                              | Validated original bytes/correlation/deadline, monotonic evaluation budget and fenced work lease                                 |
| `assessments`                           | One immutable first result per request/assessment, with exact bytes, model and probability metadata                              |
| `outbox`                                | Immutable assessment reference or safe diagnostic bytes, fenced publication lease, durable retry state and first acknowledgement |
| `interventions`                         | Immutable operation ID, actual management DB role, operator label, fixed reason and granted budget                               |

## Bounded retries and readiness

Evaluation and publication attempts/next-attempt times live in PostgreSQL. Exponential
full jitter is sampled once per recorded failure; waiting/restart never resets attempts.
Transient database and connection failures use a bounded per-call budget. If the database
is inaccessible, those connection attempts cannot themselves be persisted; they remain
bounded per worker, with no offset acknowledgement. No hidden infinite application retry
loop is used. Kafka's bounded client retries are preserved beneath publication attempts.

| Kafka environment suffix (`FRAUD_KAFKA_…`) | Default / bounds                                                                     |
| ------------------------------------------ | ------------------------------------------------------------------------------------ |
| `EVALUATION_MAX_ATTEMPTS`                  | 3, initial 1–5                                                                       |
| `PUBLICATION_MAX_ATTEMPTS`                 | 3, initial 1–5                                                                       |
| `INFRASTRUCTURE_MAX_ATTEMPTS`              | 3, 1–5; storage retries are not multiplied by the connection loop                    |
| `RETRY_BASE_SECONDS`, `RETRY_MAX_SECONDS`  | 0.5 / 5; full jitter with an exponential capped ceiling                              |
| `EVALUATION_LEASE_SECONDS`                 | 60; reserved before inference; stale owners cannot persist results                   |
| `PUBLICATION_LEASE_SECONDS`                | 60; must exceed the delivery timeout + 1                                             |
| `PROCESSING_TIMEOUT_SECONDS`               | 120; soft per-record budget, maximum 180, below Kafka's 300-second max poll interval |

Database connection, statement and lock timeouts default to 3 seconds, 5000 ms and 1000 ms:
`FRAUD_DB_CONNECT_TIMEOUT`, `FRAUD_DB_STATEMENT_TIMEOUT_MS`, `FRAUD_DB_LOCK_TIMEOUT_MS`.
`FRAUD_DB_SSLMODE` and optional `FRAUD_DB_SSLROOTCERT` configure TLS. See `.env.example`
and the [7.9.2 client guide](python-kafka-integration.md) for all Kafka connection settings.

Transient publication failures retry the **stored bytes**, not inference. Unconfirmed or
permanently failed assessment publication becomes a durable delivery HOLD on exhaustion/
permanent error; it never becomes a substitute dead letter or a new verdict. Delivery may
already have happened, so do not claim that such payments are unexecuted. Database integrity,
role/schema mismatch, lost ownership and unrecoverable client errors fail closed.

A model inference failure records its durable attempt. If the predictor has latched
unavailable, the worker stops for restart rather than exhausting every unrelated request.
The attempt/next retry survives that restart. Once the evaluation budget is exhausted
without any assessment, a canonical dead letter can be prepared.

Readiness requires a verified model, assigned Kafka worker and healthy risk storage.
Known publication failures keep readiness degraded throughout retries; a successful
claim alone does not make it healthy again. JSON-message structured logs contain only
fixed codes and allowlisted stage/attempt/kind fields, never DSNs, raw exceptions, records,
headers, passwords or balances. Health remains liveness-only.

Shutdown stops new work and acknowledgements, then waits for bounded worker cleanup.
Database contexts close and Kafka auto commit/store remain disabled. Native inference
and a stalled database/network call cannot be forcibly interrupted by the synchronous
worker; the join has a timeout, readiness stays false and late work checks stop/fencing
before publication/acknowledgement. Hard deadline/process-kill and HA qualification is
still distinct from the covered crash-replay tests.

## Safe dead letters and conflicts

Permanent invalid/legacy/expired/unsupported/model-mismatched input, or exhausted
uncommitted inference attempts, produces `FraudRequestDeadLettered.v1` on the existing
`securepay.payment-requests.v1.dlq` topic. It is **not** a fraud-assessment event and cannot
authorize posting. No assessment is created for a canonical dead-lettered request.

Required diagnostic fields are:

```text
eventId, eventType, schemaVersion, producer, occurredAt,
sourceTopic, sourcePartition, sourceOffset,
requestEventId, paymentId, assessmentId,
bodySha256, keySha256, reasonCode, assessmentMayExist, redriveRequired
```

Correlation IDs/hashes may be NULL for malformed input; offset is a decimal string.
Reasons are INVALID_REQUEST, MODEL_MISMATCH, EXPIRED_REQUEST, UNSUPPORTED_INPUT,
RETRY_EXHAUSTED or CONFLICTING_PAYLOAD. The deterministic diagnostic UUID binds the source
identity/pointer, exact hashes and reason. First bytes/timestamp/pointer are persisted;
redelivery reuses them. No raw body/key/header/stack trace or claimed probability appears.

Changed bytes or key under a known UUID, or competing request/assessment identities,
produce a separate conflict diagnostic without changing the original job/result. Such
copies set `assessmentMayExist=true`: the legitimate original may already have executed,
and the diagnostic neither reverses nor invalidates that immutable history. An ambiguous
malformed identity uses a hash/broker-pointer identity rather than pretending to know it.

Only after confirmed and recorded DLQ delivery may that current input offset commit.
The worker then halts unready for intervention; it does not process later offsets or
silently skip poison. A recovered background DLQ can halt before input acknowledgement;
restart retains the source record and acknowledges it only after verifying the stored
DLQ disposition. No offset reset or new consumer group is a recovery shortcut.

The consumer uses `auto.offset.reset=error`. At assignment, only a truly unset group
cursor starts explicitly at the retained low watermark. Existing committed cursors outside
current watermarks fail closed; retention/truncation gaps cannot silently advance to a
later record. Broker retention and backup planning remain operational requirements.

## Controlled intervention

Use short-lived management credentials. The running application cannot grant retry
budgets or insert audit rows. Supply a stable operation UUID for retries of the **same**
management request; changed parameters under that operation ID are rejected.

Retry a held, unconfirmed assessment **or diagnostic** delivery after repairing the cause:

```sh
python -m app.storage.intervene \
  --operation-id 00000000-0000-4000-8000-000000000001 \
  --subject-id 00000000-0000-4000-8000-000000000002 \
  --action RETRY_DELIVERY --operator operations-user \
  --reason BROKER_REPAIRED --grant-attempts 3
```

Replace these example UUIDs with the operation ID and persisted outbox ID. Then restart
using the original group/database/model configuration. The command grants 1–5 additional
attempts (total limit capped at 100), preserves prior counters/bytes/IDs/first acknowledgements,
and records the actual database role. It does not publish on its own or change a verdict.
Already-confirmed output is not reset by this CLI.

For a **fresh, eligible, validated** canonical request dead-lettered before any assessment,
repair/restore the requested trusted model and use `RESUME_EVALUATION` with the original
request event UUID as subject and reason MODEL_RESTORED. The same operation grants a bounded
budget and makes the persisted request eligible for background recovery. Old diagnostic
bytes/history remain immutable. All normal model/policy/domain/deadline checks run again;
only then can the first assessment be prepared and delivered. No source-offset invention,
new payment, balance edit or backend hold clearing occurs.

Resumption is refused once any verdict exists (including REVIEW_REQUIRED), for expired
or unsupported snapshots, or before the original canonical DLQ is confirmed. Deadlines,
features and event identities cannot be rewritten. Malformed input or expired/ineligible
work requires authorized upstream correction/reassessment; the backend generation/review
release APIs are not implemented here. Never invent fresh balances or a replacement
financial idempotency key to bypass those boundaries.

## Validation and remaining limits

From `ai-service/`:

```sh
python -m pip install -r requirements-dev.txt
python -m pytest -q
python -m pytest -q -m integration
python -m pytest -q -m 'integration or not integration'
```

Integration tests own random-labelled Kafka 4.4.0 and PostgreSQL 17 containers, unused
localhost ports and generated, separate admin/migration/application credentials. No
existing development broker/database or data is touched. Missing Docker is an error,
not a silently skipped integration test. Small calibrated test models are disposable;
verified model/notebook artifacts are preserved. No production model is retrained.

Coverage includes both process-death windows (after durable persistence and after Kafka
acknowledgement), reservation survival through process death, competing publishers/workers,
exact replay under a different trusted model version, conflicting payloads, safe malformed
input, broker/database failures, confirmation loss before/after DB commit, durable exhausted
budgets, fences, migration checksum/forward upgrade, DLQ delivery ordering and refused/valid
management interventions. Final combined verification passed **322 tests: 292 unit and 30 real Kafka/PostgreSQL**,
with zero failures/errors/skips or warnings. See [PLAN](../PLAN.md) for commands/evidence.

Guaranteed recovery assumes the risk database and Kafka durability/retention contracts
hold. There is no claim of exactly-once transport, disk-loss/cluster-disaster recovery,
HA/process-kill capacity qualification, arbitrary-schema upgrade compatibility, automatic
policy/model download, reassessment generation advancement or high-risk review release.
Malformed original data may disappear after Kafka retention; only safe hashes/pointers
are retained. Archive/retention policy, operator UI, audit export and alerting remain
future operational work. PostgreSQL restart/restore and authenticated/TLS cluster
qualification remain separate from this disposable local test evidence.

Reference: [Psycopg transaction contexts](https://www.psycopg.org/psycopg3/docs/basic/transactions.html).

## Optional container deployment

The [container operating guide](fraud-container-operations.md) covers the opt-in Compose
profile, separate database/role bootstrap, external file secrets, migration job and
read-only model selection. Container recreation preserves the existing assessment and
delivery guarantees; it never grants permission to bypass a hold or reset offsets.
