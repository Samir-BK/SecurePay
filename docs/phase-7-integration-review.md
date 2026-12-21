# Phase 7 — Real-scorer integration and controlled activation

Verified on **2026-12-21**, branch `feature/ml-fraud-detection`. This qualifies a
**disposable educational test environment**, not a live payment cutover or production
scorer deployment. Default asynchronous admission stays disabled. No Phase 8 review
release functionality, new API contract, application runtime change, model retraining
or development-data mutation was needed.

## Tested architecture

The new `ai-service/docker/verify-payment-lifecycle.py` reuses root Compose's Kafka,
fraud image, separate risk PostgreSQL and one-shot checksum migration job. A temporary
Compose override gives the financial database a unique container name, random loopback
port and project-owned volume; Kafka also uses a random loopback host port. No existing
Compose service, host port, credentials, volume or development process is reused.

The real Spring Boot process runs a current-source Java 21 jar from a private build,
binds only to loopback and provisions the existing six topics through Spring Kafka.
A fresh database receives only a test catalog policy matching the reviewed model,
then exercises the existing one-way database cutover. The harness asserts the database
identity before test-only administrator/policy writes. No seed is packaged in an
application bean, migration, container startup or runtime configuration.

The Python service is the real non-root container, with separate runtime/migration
credentials, read-only model/metadata mounts, mandatory SHA-256 verification and the
existing calibrated Random Forest. Its digest is
`d41ae85a1fd765b2e4381cac3f3610045e62d6fb0de452cb1b4e7864613be747`,
version `1.0.0`, threshold `0.25`, features `amount`, `sender_balance`,
`recipient_balance`. Kafka carries real v2 requests and real model results. Only the
negative invalid-assessment case deliberately injects an invalid result; no synthetic
approval substitutes for inference.

The acceptance transaction captures immutable balances and the payment/workflow/request
outbox. Python persists the first result before publishing. The backend commits its
inbox/binding and gated posting together, then acknowledges Kafka. Completed posting
atomically updates balances, one balanced journal/two entries, payment/workflow state
and terminal outbox. Simulated funding remains synchronous and fraud-exempt.

## Scenarios and observations

| Scenario                                | Observed result                                                                                                                                                                                                                                            |
| --------------------------------------- | ---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Real low risk                           | `10.25` against sender `100.00`, recipient `20.00` produces wire score `0.235750`, LOW_RISK; balances become `89.75` / `30.25` with one journal                                                                                                            |
| Real high risk                          | `1000.00` against sender `1000.00`, recipient `0.00` produces REVIEW_REQUIRED; public state stays PENDING, workflow REVIEW_REQUIRED, balances unchanged, no journal                                                                                        |
| Duplicate HTTP, request and assessment  | Original payment/result reused; one journal and one risk evaluation; conflicting key/payload reuse returns 409                                                                                                                                             |
| Concurrent spending and stale snapshots | Scorer stopped, two concurrent `60.00` intents both capture `100.00` / `20.00`; both receive genuine low-risk scores after restart, but fresh posting checks complete one and durably reject the other with INSUFFICIENT_FUNDS; balances `40.00` / `80.00` |
| Invalid assessment                      | Wrong model digest is durably quarantined without binding a verdict or posting; the subsequent actual valid scorer result can complete the unaffected workflow                                                                                             |
| Node flag rollback                      | With DB mode ASYNCHRONOUS and node flag false, an existing pending replay returns PENDING without posting; fresh acceptance returns 503; attempting to reverse DB mode is rejected                                                                         |
| Broker outage                           | New transfer remains durable PENDING without a journal; funding still completes synchronously; restoring Kafka and restarting the assessor allows durable publication/processing recovery                                                                  |
| Scorer outage/restart                   | Pending requests retain their original identities/snapshots; no synchronous fallback occurs while the scorer is stopped                                                                                                                                    |
| Real frontend                           | Pending 201 is never presented as completed; double clicks submit once; explicit retries reuse the original key/body; status checking shows real completion, real review-PENDING or durable rejection after a test-only account freeze                     |

The existing backend suite additionally proves balanced direct-SQL journal attacks,
authenticated synchronous/recovery helpers and legacy pending work cannot bypass the
DB fraud gate; invalid/boundary/snapshot-less low-risk results are blocked. Existing
Python tests exercise database/broker failures, pre/post-publication crash windows,
concurrent first results, model-version changes, bounded retry exhaustion, fencing,
exact offset commits, safe DLQ and audited/refused intervention. These are fresh suite
results, distinct from earlier milestone evidence.

## Financial reconciliation

The real-model harness reuses the 15 independent SQL checks in
`backend/src/test/java/com/securepay/integration/EventDrivenIntegrityAssertions.java`
and adds three precision/snapshot/approval checks: **18 checks, zero mismatches**.
Checks cover liability balances, system clearing/funding equality, no overdrafts,
exactly one journal per completed payment, no journals for pending/rejected payments,
two exact balanced lines, debit/credit account relationships, request snapshot content,
terminal event payload/causation, stream sequence continuity, immutable transport hashes,
inbox completion and fraud approval/binding requirements.

Final real-model test database totals, including the async browser matrix:

| Evidence                              |   Count |
| ------------------------------------- | ------: |
| Payments                              |      56 |
| Completed payments                    |      44 |
| Rejected payments                     |       6 |
| Pending payments, all REVIEW_REQUIRED |       6 |
| Transfers / durable risk assessments  | 21 / 21 |
| Balanced journals / ledger entries    | 44 / 88 |
| Financial outbox events               |      71 |
| Reconciliation mismatches             |       0 |

All financial outbox events were published and all risk delivery rows were DELIVERED.
The six pending reviews have no journal. The 21 requests have 21 persisted model
assessments; duplicates do not create extra evaluations or financial postings.
The separate existing synchronous browser runner also reported zero mismatches across
143 payments, 130 journals, 260 entries and 142 outbox events, including its intentionally
unposted test recovery intents. These belong to a different disposable database.

## Fresh validation

| Command / suite                                                                   | Result                                                                              |
| --------------------------------------------------------------------------------- | ----------------------------------------------------------------------------------- |
| Java 21 private-copy `./mvnw clean test package` (offline task-local Maven cache) | **532 tests**, 42 classes, zero failures/errors/skips; packaged current-source jar  |
| Frontend `npm test`                                                               | **312 tests**, 22 files                                                             |
| `npm run test:fullstack`                                                          | **5 real-HTTP tests** and **57 Playwright tests**; zero reconciliation mismatches   |
| `verify-payment-lifecycle.py --browser`                                           | Real-model HTTP/Kafka qualification and **15 new async Playwright tests**           |
| Fraud `python -m pytest -q -m 'integration or not integration'`                   | **328 tests**, including 30 real Kafka/PostgreSQL cases; zero failures/errors/skips |
| Offline ML `python -m pytest -q`                                                  | **26 tests**; temporary fixture models only, verified artifacts untouched           |
| Frontend lint, strict typecheck, format check and production build                | All passed; no warnings suppressed                                                  |

Both browser suites cover Chromium, Firefox, WebKit and emulated touch phone/tablet
viewports. Existing native-zoom/server-expiry checks also ran. The 15 async cases check
pending/completed/rejected presentation, original-intent retries, session logout,
responsive overflow and automated axe WCAG-tagged checks. No screen-reader or physical
assistive-device check was performed; this is not WCAG conformance certification.

Warnings were preserved: the offline ML suite emitted one MLflow/SQLAlchemy
`SADeprecationWarning` and two MLflow/Pandas `Pandas4Warning` messages. The existing
browser runner emitted Node NO_COLOR/FORCE_COLOR notices. They were not suppressed or
used to weaken a test. They do not indicate a financial reconciliation failure.

## Reproduction

Prerequisites: Docker Compose v2 with `!override` support, Java 21, Maven wrapper,
frontend dependencies and Playwright's installed Chromium/Firefox/WebKit engines, plus
the explicitly reviewed local model/metadata files. Do not copy development `.env` into
the test environment.

```sh
# From repository root; the runner builds a current-source jar in a private directory/cache:
python3 ai-service/docker/verify-payment-lifecycle.py --browser
# Optional: copy a previously verified Maven cache as a read-only seed source for a faster build:
SECUREPAY_TEST_MAVEN_CACHE_SEED=/path/to/cache python3 ai-service/docker/verify-payment-lifecycle.py --browser
# Optional: reuse an explicitly built current-source test artifact:
python3 ai-service/docker/verify-payment-lifecycle.py --backend-jar /path/to/private-build/securepay-0.0.1-SNAPSHOT.jar --browser
```

The runner creates new random names/ports/passwords, ignores root `.env`, enables async
only in its own Spring process/database, and removes only its project containers,
networks, volumes, test image tag and child processes in `finally`. Its `--browser`
fixture permits only a loopback origin, a strict random test-project prefix and the
specific container ID; browser control verifies Compose ownership before start/stop
or test-only financial-status fixture changes. Do not invoke the async Playwright config
against an arbitrary existing backend.

Normal runtime setup remains in [container operations](fraud-container-operations.md),
[Python transport](python-kafka-integration.md) and [risk recovery](risk-failure-recovery.md).

## Controlled activation and rollback safeguards

**This milestone authorizes activation only inside the disposable harness.** A passing
suite is not approval to modify development/production execution control, seed a live
catalog policy or enable admission in shared environments.

For an explicitly approved future environment, the reviewed sequence is:

1. Inventory all backend nodes, scorer instances, consumer groups, pending transfers,
   database modes and immutable catalog/model contracts. Protect database/Kafka access;
   take verified backups and establish metrics/reconciliation baselines.
2. Provision and verify topics, separate migrated risk storage/roles, trusted artifact
   and metadata pins, publisher/inbox/recovery components and scorer readiness. Keep
   admission off. Readiness alone is not a verdict or policy approval.
3. Obtain separate model/policy approval. Under admission maintenance, resolve/convert
   legacy pending work through the existing guarded procedure. The one-way database
   cutover must commit with a matching enabled policy. Never seed fake low-risk verdicts.
4. Roll out matching node admission/policy settings and verify every node before accepting
   transfers. Configuration mismatch must produce unavailable acceptance, never fallback.
5. Observe real requests/results, inbox/deduplication, risk persistence and reconciliation;
   retain an independently approved rollback/pause plan and stop criteria.

A safe rollback is a **pause**, not reversal to synchronous execution:

- Disable new transfer admission consistently; with an already-async database, a false
  node flag rejects new transfer acceptance with 503 while gated replays remain status
  reads. Do not reinterpret a pending intent as permission to post synchronously.
- If financial processing must also pause, stop all relevant consumers/recovery workers
  and scorer/publisher instances under controlled operations. Turning off admission alone
  does not prevent an already-approved result from completing through the valid consumer.
- Preserve the database mode, policy/history, workflow/assessment records, original keys,
  event IDs, result bytes, inbox, outboxes and committed offsets. Do not reset offsets,
  discard the risk volume, erase holds or replace pending intents with new keys.
- Restore infrastructure or the approved image/model configuration, then resume processing
  under the same gates and reconcile before reopening admission. Fresh funds/eligibility
  and unexpired matching assessments remain mandatory; review, quarantine or expiry is
  never an automatic approval. No generic SQL mode reversal/ledger repair is supplied.

The test verifies node-flag mismatch, pending replay, attempted DB reversal and subsequent
safe gated recovery. Existing regression tests verify direct posting/recovery bypasses
are rejected. Mixed-version multi-node rollout and disaster restore require separate
qualification; a single-node disposable run cannot prove those properties operationally.

## Confirmed defects and remaining limits

No confirmed application integration defect required changing runtime source, public
API contracts or applied migrations. This milestone adds missing real-model full-stack
and async browser coverage, not a second payment execution path. Test-only account
freezes and an invalid assessment are explicit fixtures, not new business endpoints.

Default asynchronous admission remains false, no live scorer/policy deployment is
activated, and Phase 8 review release is not implemented. High-risk review remains
public PENDING because the existing API does not expose a review workflow state.
The frontend uses explicit status checks; no automatic polling/push or new filters are
introduced. Existing memory-only session/recovery and page-reload limitations remain.

Container verification covers Linux ARM64; AMD64, HA, TLS/SASL/ACL deployment, genuine
multi-node failover, backup/restore drills, retention/cleanup, production load and
screen-reader/physical-device testing remain open. Local Kafka/PostgreSQL are single
nodes with plaintext local transport. At-least-once delivery can duplicate messages;
correctness depends on retained durable stores, deduplication and the existing fraud
and accounting constraints. The synthetic PaySim model is not validated for real banks.
