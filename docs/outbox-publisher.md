# Transactional outbox publisher — Milestone 6.3

**Current Phase 6 checkpoint:** Phase 6 is complete. The current relay publishes typed request, terminal and sanitized
diagnostic records; V7 supports audited exact-byte replay while retaining first acknowledgements.
The terminal-only 6.3 descriptions below are historical. See [completion](phase-6-completion.md)
and [operations](event-pipeline-operations.md) for current behavior; admission stays disabled.

**Current checkpoint:** [Milestone 6.4](asynchronous-transfer-foundation.md) extends the relay
to typed assessment requests and matching request diagnostics. Live cutover remains disabled.
[Milestone 6.5](fraud-result-consumer.md) adds Kafka-origin sanitized result diagnostics
and null-ID-safe DLQ keys. The terminal-only descriptions below record the original 6.3
scope and validation.

Milestone 6.3 implements **terminal-event publication**, not asynchronous payment
execution. Transfers and simulated administrator funding keep their existing synchronous
acceptance/posting, authorization, idempotency, exact-money and ledger behavior. No fraud
requests, assessments or financial consumers are enabled. See the [architecture design](event-driven-architecture.md)
and [Kafka infrastructure setup](kafka-local-setup.md).

## Enable explicitly

The default is off. Start Kafka and provision the configured topics using the existing
setup, then export both flags before restarting Spring:

```sh
export SECUREPAY_KAFKA_ENABLED=true
export OUTBOX_PUBLISHER_ENABLED=true
cd backend
./mvnw spring-boot:run
```

Export the DB/JWT environment first as described in [README](../README.md); Spring does
not load the root `.env` automatically. Do not copy test credentials or use automated
checks against a development database. The implementation was verified using disposable
containers only; no development database was migrated or populated by this task.

| Setting                                               | Default     | Meaning                                                                          |
| ----------------------------------------------------- | ----------- | -------------------------------------------------------------------------------- |
| `OUTBOX_PUBLISHER_ENABLED`                            | `false`     | Starts only the terminal/diagnostic relay; requires Kafka infrastructure enabled |
| `OUTBOX_PUBLISHER_BATCH_SIZE`                         | `10`        | Maximum claims per poll, including diagnostics; validated 1..100                 |
| `OUTBOX_PUBLISHER_POLL_INTERVAL`                      | `1s`        | Fixed delay after each bounded turn, not an end-to-end delivery guarantee        |
| `securepay.outbox.publisher.initial-delay`            | `5s`        | Startup delay; topic provisioning completes during context initialization        |
| `securepay.outbox.publisher.lease-duration`           | `30s`       | Renewable claim lease; validated at least 30 seconds                             |
| `securepay.outbox.publisher.heartbeat-interval`       | `5s`        | Separate executor renews active leases during Kafka I/O                          |
| `securepay.outbox.publisher.acknowledgement-timeout`  | `25s`       | Future wait after the bounded producer metadata/send call                        |
| `securepay.outbox.publisher.retry-base` / `retry-max` | `1s` / `5m` | Exponential full-jitter retry bounds                                             |
| `securepay.outbox.publisher.circuit-cooldown`         | `30s`       | Local circuit-breaker pause after ambiguous infrastructure failure               |

Non-environment settings can be overridden through standard Spring configuration, but
invalid bounds fail startup. Required producer settings are checked at startup: `acks=all`,
idempotence, in-flight=1, string keys, byte-array values, positive retries, no Kafka
transactional producer, and delivery/acknowledgement timeouts compatible with the lease. Validation also rejects excessive metadata blocking
and inconsistent delivery/request/linger bounds.
A separate heartbeat executor allows renewal while send/ack waits block the relay worker.
These settings do not create a distributed Kafka/PostgreSQL transaction.

## Forward migration and historical data

[V4](../backend/src/main/resources/db/migration/V4__reliable_outbox_delivery.sql) is a new
forward-only migration. V1/V2/V3 are unchanged. Plan a coordinated maintenance/drain
window: V4 takes an exclusive outbox table lock, backfills historical rows and creates
indexes/constraints transactionally. This is not a zero-downtime migration claim.

- `payment_event_streams` owns a monotonic per-payment sequence and token/lease. This
  counter is independent of `Payment.@Version`; aggregate_version stays the original snapshot.
- `outbox_events` gains sequence/schema/topic, immutable envelope, exact UTF-8 bytes and
  SHA-256, delivery state, due time, safe failure code, claim token and last-attempt time.
  Unique `(payment_id,event_sequence)` replaces `(payment_id,aggregate_version)`;
  a partial unique index permits exactly one terminal event per payment.
- A BEFORE INSERT trigger allocates the sequence and freezes transport data in the
  existing financial transaction. Current JPA terminal writers need no new arguments,
  reserialization or financial-service changes. Transaction rollback also rolls back
  stream allocation, transport data and financial changes.
- Historical IDs, payloads, created_at, aggregate versions, attempts and existing first
  publication timestamps remain intact. Historical terminal events normally receive
  sequence 1. Counters start at the highest backfilled sequence. Previously unpublished
  rows remain eligible; no invented acknowledgement or automatic suppression is introduced.
- **Every current business outbox row is routed only to `securepay.payment-events.v1`.**
  Neither the database routing constraint nor the publisher permits sending one to the
  request/assessment topics. Historical transfers do not cause fraud assessment or posting.
- Content/hash/sequence are immutable; updates to delivery state require a live claim.
  Published first-ack metadata cannot be cleared/replaced. Deletion/truncation of outbox,
  stream and quarantine history is blocked. Conflicting historical terminal duplicates
  cause migration failure for explicit investigation; they are not silently discarded.

`message_quarantine` is a separate durable diagnostic outbox. Its composite foreign key
references original outbox metadata, avoiding a financial payment-row lock in relay
quarantine transactions. It stores stable sanitized diagnostic bytes, hash/IDs, safe
reason, timestamps, attempts, due time and its own fenced row lease. It never copies
original payloads, arbitrary headers, idempotency keys or exception messages to Kafka.

Full fraud-policy/workflow/assessment/inbox schemas and request-specific semantic keys
remain later migrations. V4 deliberately does not install a fraud gate while existing
synchronous transfers remain authorized. A later cutover must install the strict gate.

## Claims, ordering and publication

1. A short READ COMMITTED / REQUIRES_NEW JDBC transaction finds the lowest unpublished
   sequence per stream and uses `FOR UPDATE SKIP LOCKED` on stream rows. Only a due,
   non-quarantined head with no live owner can be claimed. Each attempt gets a random
   fencing token; attempts and last-attempt time commit before sending.
2. A poll processes at most the batch limit, claiming one item immediately before each
   send. It does not pre-claim a queue that can expire while waiting. Business and
   diagnostic preference alternates, including across single-item polls, to avoid starvation.
3. No payment/user/account locks are taken by relay transactions. No database transaction
   or stream lock spans Kafka I/O. Calling the relay from an active caller transaction is
   rejected. Separate short transactions renew the lease while the worker waits.
4. Strict validation checks terminal/diagnostic allowlists, correlation/UUIDs, schema,
   hash, UTF-8, unknown/duplicate fields, status, exact string money, safe rejection codes
   and the 64 KiB application-value limit before sending. Stored historical payloads are
   never repaired by rewriting them. Unsupported/invalid historical content is quarantined.
   The database retains original history, including oversize poison; the relay enforces
   the wire-size cap so such rows can still be durably quarantined.
5. The Kafka key is payment UUID; eventId and stored bytes are reused exactly. Only
   PaymentCompleted.v1 / PaymentRejected.v1 go to the terminal topic. A received broker
   acknowledgement permits a token/expiry-checked database acknowledgement and lease release.
   A stale owner cannot mark published or advance the stream after takeover.
6. Retry or quarantined heads block later events in that stream. Unrelated payments can
   progress. Diagnostic publication never releases a poisoned business head.

The relay implements **at-least-once delivery**. A broker commit followed by a lost
acknowledgement, database acknowledgement failure or process crash may publish a duplicate.
Producer idempotence does not remove this cross-session window. Stable IDs/bytes allow
future consumers to deduplicate; no financial consumer is supplied here. Lease fencing
cannot undo an already in-flight Kafka send; late duplicates can arrive after newer events.
There is no cross-topic or per-account FIFO guarantee.

## Failure tracking and recovery

Transient send/acknowledgement failures are conservatively recorded as `ACK_UNCERTAIN`:
even a failed wait must not imply the broker has no record. The original event returns
to READY with a durable due time and exponential jitter from 1 millisecond up to
`min(1s * 2^(attempt-1), 5m)`. A per-process circuit breaker pauses new claims for 30 seconds;
other instances still observe persisted due times and leases. Valid events are not
automatically discarded after a retry limit. A restart loses the local circuit timer,
but retains database retries/ownership state.

If PostgreSQL is unavailable after sending, the claim/attempt already persists and lease
expiry permits recovery. A process crash likewise needs no explicit unlock. An expired
owner cannot renew or acknowledge after takeover. Logs contain IDs/allowlisted codes,
not event bodies or exception text. Backlog warnings occur at ten attempts or five minutes
of event age. Milestone 6.6 adds bounded metrics; external alerting and backlog admission controls remain future work.

Invalid contracts, serialization failures and broker record-too-large rejections are
quarantined without changing payments. The same transaction records one sanitized
MessageQuarantined.v1 diagnostic for the terminal `.dlq`; that diagnostic uses independent
leased delivery/retry tracking. A diagnostic that is itself invalid is held QUARANTINED
without recursively manufacturing diagnostics.

Inspect metadata only, for example:

```sql
SELECT delivery_state, count(*) FROM outbox_events GROUP BY delivery_state;
SELECT id, attempts, last_error_code, next_attempt_at, last_attempt_at
FROM outbox_events WHERE delivery_state IN ('READY','CLAIMED','QUARANTINED')
ORDER BY created_at, id LIMIT 100;
SELECT delivery_state, count(*) FROM message_quarantine GROUP BY delivery_state;
```

Milestone 6.6 adds [audited application-service redrive](event-pipeline-operations.md),
without a public redrive/admin API or archive policy. Do not reset published_at, delete
receipts/history or mutate payloads as a recovery shortcut. Quarantined streams reopen
only through the validated audited operation. Stopping the relay does not stop default
synchronous funding/transfers. Broker disk loss on local RF=1 is not solved by this milestone.

## Tests and scope

```sh
cd backend
./mvnw -Dtest=OutboxPublisherConfigurationTest,TerminalEventValidatorTest,OutboxPublisherTest,OutboxPublisherIntegrationTest,LedgerPersistenceIntegrationTest test
./mvnw clean test
```

The publisher suite uses actual disposable Kafka/PostgreSQL with a fresh schema per case.
It checks successful terminal publication, real unreachable-broker failure/recovery,
concurrent bounded publishers, duplicate original bytes after broker ack/database tracking
failure, lease takeover/stale acknowledgements, heartbeat renewal, skip-locked behavior,
stream sequencing/head blocking, poison isolation/sanitized DLQ, historical V3 upgrade,
immutable/fenced delivery metadata, transaction-free I/O and financial rollback.
Configuration/contract tests cover unsafe overrides, wrong topics/types, precision,
UTF-8, hashes/field limits and sensitive-field rejection. Existing financial tests keep
publishing disabled even if developer environment flags are exported.

### Validation recorded on 2026-12-17

`./mvnw clean test` passed **360 tests**, with zero failures, errors or skips. This
includes **54 new outbox checks**: 19 configuration cases, 14 wire-contract cases,
5 bounded-jitter cases and 16 PostgreSQL/Kafka integration cases. The existing financial
HTTP smoke, funding/transfer/concurrency, authorization, idempotency, ledger and migration
regressions all passed. V4 was tested against both an empty database and historical V3
terminal rows. V1/V2/V3 are byte-for-byte unchanged.

The acknowledgement-failure test observed two Kafka records with identical original
bytes/event ID and one financial journal. Successful publication preserved account
balances/journals, and historical outcomes produced no request-topic records. Expected
broker-error/quarantine logs in these tests are deliberate failure injections, not suite failures.
Testcontainers resources and per-test schemas are disposable; development services/data
were not used. Markdown formatting, local-link targets and diff whitespace were checked.
Frontend/browser suites were not rerun because no frontend/API/payment behavior changed.

Historical limitations at 6.3 completion: no fraud execution/consumers/inboxes, request events, published-event
redrive, archive cleanup, secure multi-broker deployment, external alerting or production
load/failover qualification. The relay is serial within each process, with bounded turns
but not a fixed wall-clock batch deadline; scale-out uses safe metadata claims. Frontend
contracts and financial behavior are unchanged.

## Milestone 6.6 operational extension

[Observability and redrive](event-pipeline-operations.md) adds protected Prometheus/health,
bounded pipeline metrics and V7 audited replay through the same relay. Acknowledged
replays retain their first `published_at`; current queue eligibility uses delivery state.
The immutable event ID/bytes, sequencing, lease fencing and retry counters remain intact.
No automatic DLQ replay or asynchronous admission is enabled.
