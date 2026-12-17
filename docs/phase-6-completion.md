# Phase 6 completion report

Completed 2026-12-18 on `feature/event-driven-payments`, within the educational scope.
Milestones **6.1–6.8 are complete**. Phase 7 fraud-model work remains planned.
**Asynchronous admission stays disabled**; completion is not approval for live cutover.

## Architecture and delivery

HTTP acceptance persists payment intent in PostgreSQL. In separately enabled async mode,
PENDING payment, workflow, assessment snapshot and PaymentRequested.v1 outbox event commit
atomically. The fenced relay publishes stored bytes after commit; the validated Kafka
result consumer joins inbox, decision binding, financial posting and terminal outbox in
one database transaction, then acknowledges Kafka. No distributed DB/Kafka transaction
or exactly-once transport is claimed. Duplicate delivery cannot create another posting.
Administrator simulated funding remains synchronous and independent of scoring/Kafka.

| Milestones | Delivered                                                                                                                                                            |
| ---------- | -------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| 6.1–6.2    | Versioned contracts/design; pinned Kafka 4.4.0 KRaft, host/container listeners, explicit topics and Boot-managed clients.                                            |
| 6.3        | Bounded stream-head publication, immutable bytes/IDs, sequencing, renewable fenced leases, acknowledgement tracking, jitter/backoff and sanitized diagnostic outbox. |
| 6.4–6.5    | Atomic async acceptance, DB fraud gates, strict correlated results, transactional inbox/first-decision binding and bounded durable posting recovery.                 |
| 6.6        | Bounded-label metrics, secured Actuator/Prometheus, cached Kafka health, safe pipeline logging and audited exact-identity redrive.                                   |
| 6.7–6.8    | Real HTTP/Kafka/PostgreSQL financial journeys, independent reconciliation, aligned documentation and this completion record.                                         |

## Migrations and contracts

Applied migrations stay immutable. V1–V3 retain users, accounts, exact-money payments and
sealed double-entry accounting. Phase 6 adds only forward migrations:

| Migration | Persistence / guards                                                                                                                                                           |
| --------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------ |
| V4        | Payment streams, independent event sequences, frozen envelopes/bytes/hashes, fenced relay state and sanitized quarantine/diagnostic publication.                               |
| V5        | Approved-policy catalog, immutable assessment snapshots, transfer workflows, typed request links, one-way execution control and fraud gates. No policy/verdict/cutover seeded. |
| V6        | Stable logical inbox, immutable first-result bindings, leased/bounded retry tasks and Kafka-origin diagnostics. No committed PROCESSING receipt.                               |
| V7        | Immutable operator repair audit and protected replay metadata; original identity, bytes, retry history and first acknowledgement preserved.                                    |

Business JSON envelopes use schemaVersion 1, stable UUID event IDs and payment-UUID keys:

| Topic                            | Contract / boundary                                                                                                                             |
| -------------------------------- | ----------------------------------------------------------------------------------------------------------------------------------------------- |
| `securepay.payment-requests.v1`  | PaymentRequested.v1; assessment ID/generation, accepted version/fingerprint, expected model/policy and deadline. Real risk consumer is Phase 7. |
| `securepay.fraud-assessments.v1` | FraudAssessmentCompleted.v1; LOW_RISK, REVIEW_REQUIRED or ERROR, correlated request/model/hash. Only test fixtures currently produce results.   |
| `securepay.payment-events.v1`    | PaymentCompleted.v1 / PaymentRejected.v1; terminal facts, never instructions to post.                                                           |
| Each topic's `.dlq`              | Separate MessageQuarantined.v1 diagnostic schema; safe IDs/coordinates/hash/reason only, no raw malformed body, credentials or exception text.  |

Local topics have three partitions, RF=1/min-ISR=1, delete retention 7 days for request/
result, 30 days for terminal facts and 14 days for diagnostics. These are development
settings, not a resilient or legally qualified retention policy. Contracts reject invalid
UTF-8/JSON, duplicate/trailing tokens, unexpected fields and values over 64 KiB. No names, emails,
JWTs or idempotency keys are added to financial transport; account UUIDs and fingerprints
remain sensitive metadata. See the [architecture](event-driven-architecture.md).

## Configuration and financial guarantees

`SECUREPAY_KAFKA_ENABLED`, `OUTBOX_PUBLISHER_ENABLED`, `FRAUD_CONSUMER_ENABLED` and
`TRANSFER_ASYNC_ENABLED` default to **false**. The policy name is empty and V5 starts the
database in SYNCHRONOUS mode. Provisioning, publication and consumption are independent
opt-ins; none authorizes admission or changes DB mode. No live database was inspected or
changed by finalization. See [setup](kafka-local-setup.md) and [operating controls](event-pipeline-operations.md).

- EUR/BigDecimal and numeric cent/bounds constraints; no overdrafts, reservations or
  external settlement. One sealed balanced journal/two matching entries per completion;
  PENDING/REJECTED have no financial journal.
- Actor/type-scoped HTTP idempotency and canonical fingerprints; new/replay responses
  remain 201/200. Public states stay PENDING/COMPLETED/REJECTED. Review/technical holds
  stay PENDING; successful assessment permits a fresh funds/eligibility check, not a guarantee.
- Payment → sorted shared users → sorted accounts locks; financial updates, journal,
  terminal payment/event and consumer receipt commit together. Background posting joins
  the transaction and derives identity from the persisted payment, never a fabricated JWT.
- Strict first-result binding/deduplication, current policy/deadline/ownership checks and
  the database gate protect every gated execution/recovery path. No approval or synchronous
  fallback on failure. Delayed posting retries preserve budgets and holds.
- Outbox retries use existing jitter/circuit/leases; five durable delayed posting attempts
  use 1/5/30/120/300-second delays. Untracked consumer failures remain unacknowledged and
  redeliver with backoff. DLQ never auto-redrives. Controlled admin service repair is audited,
  preserves bytes/identity, and cannot reopen applied receipts or clear fraud holds.
- Public root health is status-only; management details/info/metrics/Prometheus require
  current active ADMIN JWTs. Metrics use bounded tags and cached state; no monitoring stack.

## Verified evidence — reused, not rerun in 6.8

Milestone 6.7 final `./mvnw clean test` on **2026-12-18** passed **510 tests**, zero
failures/errors/skips. Existing Surefire reports and the successful final-run record were
checked during finalization; **no regression, frontend or browser suite was rerun**.
The 6.7 [financial integrity review](../backend/docs/event-driven-financial-integrity-review.md)
records 15 real HTTP/PostgreSQL 17/Kafka 4.4.0 journeys and 225 successful reconciliation
checks. Scenarios cover success/review, duplicates, broker outages/quarantine/repair,
rollback/redelivery, redrive, concurrent spending/opposite directions, expiry, posting-time
insufficient funds, authorization and direct-SQL fraud-gate rejection.

Across separate disposable scenario end states: **35 payments, 30 journals, 60 entries,
50 business outbox events, 19 inbox receipts and 3 repair audits; zero mismatches**.
Synthetic policies/results and one-way cutover exist only in those disposable tests.
V1–V7 checksums were preserved. 6.8 validates documentation consistency, formatting and
local links, and confirms non-documentation files remain unchanged from its starting state.

## Remaining limits and Phase 7 boundary

Phase 6 is complete as a disabled-by-default backend pipeline, not as a real fraud service
or production-ready deployment. Phase 7 retains dataset/feature selection, leakage prevention,
model evaluation and precision/recall thresholds, MLflow/MLOps, Python inference/Kafka
integration and risk-owned durable request/result deduplication/outbox. No dataset/model
has been selected or installed; test scores are not real inference.

Live admission still requires a genuine approved assessor/policy, authenticated encrypted
broker access, operating readiness, coordinated drain/legacy-pending conversion and separate
cutover approval. RF=1, broker pause/SQL fault tests and cached metrics do not establish HA,
disk-loss/process-kill resilience, exhaustive concurrency or production load qualification.
Frontend/browser cutover qualification was not repeated by 6.7/6.8.

Reassessment/generation advancement, authorized review release/UI, generic PENDING recovery,
operator HTTP/CLI/UI, archive policy, backlog admission controls, alerting/scrape credentials,
DB runtime/schema-owner separation and reconciliation scaling remain debt or later scope.
Phase 8 review, Phase 9 hardening and Phase 10 deployment remain planned. See [PLAN.md](../PLAN.md).
Git commits, pushes and merges are separate work; finalization leaves changes uncommitted.
