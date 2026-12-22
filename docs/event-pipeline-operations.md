# Event pipeline operations — Milestone 6.6

**Current Phase 8 boundary:** the real Python assessor and audited human review
execution/API/UI are implemented. V9 creates canonical pending reviews/audits; V10 requires
immutable audit-linked execution authority without changing REVIEW_REQUIRED evidence.
Approval is not completion; all recovery respects current eligibility, deadlines, policy,
funds and fraud gates. See [Phase 8 completion](phase-8-completion.md),
[decision recovery](fraud-review-decisions.md) and [API](fraud-review-api.md).
Original Phase 6 design/checkpoints and their future-scope statements below are historical.
Default asynchronous admission remains disabled; no live policy/cutover is authorized.

**Historical Phase 6 checkpoint:** Phase 6 is complete; see the [completion report](phase-6-completion.md) and
[6.7 financial review](../backend/docs/event-driven-financial-integrity-review.md) for
verified end-to-end evidence. The 510-test result is reused for documentation-only 6.8;
no suite was rerun. Admission remains disabled and there is no real risk service.

The existing fenced outbox relay, transactional consumer inbox and bounded deferred worker
remain the only retry infrastructure. This milestone adds observability and audited repair;
it does **not** enable asynchronous admission, install an assessor, approve a policy, change
payment HTTP contracts or add a monitoring stack. Keep `TRANSFER_ASYNC_ENABLED=false` and
the database mode `SYNCHRONOUS` until separately approved cutover.

## Management endpoint access

| Endpoint                                       | Access and behavior                                                                                                                 |
| ---------------------------------------------- | ----------------------------------------------------------------------------------------------------------------------------------- |
| `GET /actuator/health`                         | Public, status only for anonymous/non-admin callers. Existing HTTP/funding health remains independent of an optional broker outage. |
| `GET /actuator/health/messaging`               | Current active ADMIN JWT; dedicated broker readiness. UNKNOWN/disabled/unprobed and KAFKA_UNAVAILABLE map to 503.                   |
| `GET /actuator/health/kafka`                   | Current active ADMIN JWT; cached broker component.                                                                                  |
| `GET /actuator/metrics` and its meter subpaths | Current active ADMIN JWT.                                                                                                           |
| `GET /actuator/prometheus`                     | Current active ADMIN JWT; Prometheus text export.                                                                                   |
| `GET /actuator/info`                           | Current active ADMIN JWT; no environment contributor enabled.                                                                       |

All other management paths/methods remain denied, including the discovery endpoint,
`env`, `beans`, `configprops` and `loggers`. Credentials/roles are rechecked through the
existing JWT converter; a suspended/downgraded operator loses access. No alternative
management port or basic-auth bypass is configured. Use TLS and network access controls
when deploying. No scrape-specific service account/token rotation mechanism is supplied;
the current short-lived administrator bearer contract still applies. Never put tokens in
URLs, Git, shell history or scrape examples checked into the repository.

The Kafka indicator performs a cached probe every 30 seconds, first after 5 seconds,
only when Kafka infrastructure is enabled. Admin request/overall timeouts are 2 seconds,
plus at most 1 second for closing the probe client. It makes no broker call during HTTP
health reads, Prometheus scrapes, or application construction. `securepay.kafka.available`
is 1 for the last successful probe, -1 for a failed probe, and 0 for disabled/unprobed.
The optional component reports KAFKA_UNAVAILABLE, rather than global DOWN, so a broker
outage does not make healthy synchronous funding unavailable. Check the messaging group
for asynchronous readiness; public root health alone is not a cutover-readiness check.
These are cached observations, not proof that the next send will succeed. Explicit
DOWN/OUT_OF_SERVICE mappings remain 503: defining a custom status mapping otherwise
replaces Spring Boot's defaults.

## Metrics and structured logs

Spring Boot manages Micrometer/Prometheus versions (Micrometer 1.18.0 at this milestone).
Application names below use Micrometer dot notation; Prometheus normalizes dots to
underscores and adds `_total`, `_seconds`, etc. as appropriate.

| Meter                                   | Meaning / bounded tags                                                                                                                                                    |
| --------------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `securepay.pipeline.events`             | Attempts/delivery outcomes, consumer duplicates, delayed retries/holds, durable new quarantine records and redrive outcomes. Tags: fixed `path` and `outcome` enums only. |
| `securepay.pipeline.processing`         | Outbox send/ack, consumer handling and retry-worker processing durations; fixed `path` only.                                                                              |
| `securepay.outbox.backlog`              | Pending stream records, including quarantined heads and acknowledged records queued for audited replay; fixed `state`.                                                    |
| `securepay.outbox.oldest.age`           | Age in seconds of the oldest non-PUBLISHED business outbox record.                                                                                                        |
| `securepay.consumer.inbox.records`      | Durable APPLIED/RECORDED/IGNORED/QUARANTINED/DEFERRED receipt counts; fixed `state`.                                                                                      |
| `securepay.consumer.retry.backlog`      | READY/RUNNING/HELD task counts; fixed `state`.                                                                                                                            |
| `securepay.quarantine.records`          | Retained diagnostic records by fixed delivery `state`, including successfully delivered diagnostics. Publication does not resolve a quarantine.                           |
| `securepay.pipeline.snapshot.available` | 1 after successful DB sampling, 0 initially or on sampling failure. Last successful values are retained on failure.                                                       |
| `securepay.kafka.available`             | Cached broker probe described above; no tags.                                                                                                                             |

DB gauges are sampled every 15 seconds (first after 5 seconds), outside scrape requests.
Override the `securepay.observability.snapshot-interval`, `snapshot-initial-delay`,
`kafka-probe-interval` and `kafka-probe-initial-delay` Spring properties when required.
Sampling is eventually consistent and grouped counts need production-scale query/retention
qualification; inspect `snapshot.available` before interpreting
zero/stale values. Counters/latencies are process-local operational observations, not
financial reconciliation totals. A duplicate delivery can return APPLIED without posting
again; use the separate duplicate count and the durable inbox/journal for financial truth.
State/job/quarantine counters emitted within transactions register after-commit callbacks;
rolled-back work does not increment them. A crash after commit but before metric emission
can still lose an observation. Neither counters nor cached gauges replace database audit.

No event/payment/user/account IDs, idempotency keys, hashes, exception text, broker offsets
or arbitrary topics are metric labels. Native Kafka/Spring-Kafka metric families are
disabled to avoid client-ID/topic cardinality; existing HTTP/JVM/system meters remain.
Console logs use ECS JSON. Pipeline failure messages use fixed operation/outcome/code
vocabularies; no raw body/key/JWT/credentials or exception cause is attached. The configured
producer listener replaces the default record-key logging. Untracked consumer exceptions
are sanitized before container error handling; offset acknowledgement still fails.
Retry-worker failures retain their durable lease and stop that batch with a safe signal.
Third-party infrastructure may still log connection metadata and database diagnostics;
restrict log access and do not enable SQL bind-value, Kafka payload or HTTP-body debugging.

Suggested operational checks (no alert server installed): alert on current outbox/inbox
QUARANTINED state or retry HELD work (not the total retained diagnostic history), snapshot sampling failure, messaging unavailability, oldest backlog age > 5 minutes,
publication attempts >= 10 per persisted record, and sustained retry/deferred rates.
Inspect the persisted records for per-event attempt counts; IDs belong in controlled
investigation queries, never in metric labels.

## Audited redrive

`EventRedriveService.redrive(requestId, target, eventId, expectedHash, reason, originalBytes)`
is a controlled **application operation**, deliberately without a public HTTP endpoint,
CLI or UI. Integrate it only into trusted operator tooling that supplies the authenticated
administrator SecurityContext. No ad-hoc SQL update is the supported redrive path.
Actor identity comes exclusively from authentication and current active ADMIN eligibility
is shared-locked in the same transaction. Consumer operations preserve payment → sorted
shared users (including operator) → sorted accounts locking. Operation transactions are
bounded at 10 seconds, with no Kafka I/O while financial rows are locked.

V7 adds immutable `event_redrive_audit` records with operator, request identity, target,
original event/payment identity and body hash, allowlisted repair reason, prior state and
time. It contains no raw payload, key, credential or free-form reason. Changes/deletion/
truncation are blocked. A repeated `(actor, requestId)` with the same target/hash/reason
returns the existing audit without requeueing; conflicting reuse fails. Accepted audit and
reopen/effect commit together. Failed attempts emit sanitized rejection signals and do
not create misleading accepted-operation audit rows.

Procedure:

1. Stop/repair the identified infrastructure/configuration fault. Investigate using the
   quarantine, inbox, workflow, assessment and outbox metadata; preserve the original event
   identity and exact bytes from the outbox or retained original Kafka record. Do not copy
   the diagnostic DLQ envelope into the business channel or invent replacement bytes.
2. Authenticate as an active administrator. Generate an operation request UUID once and
   choose `INFRASTRUCTURE_REPAIRED` or `CONFIGURATION_REPAIRED`. Supply the expected original
   SHA-256; it must match persisted evidence. Keep that request UUID on uncertain retries.
3. For OUTBOX, only QUARANTINED or PUBLISHED business records can reopen. Contract validation
   must pass and the stream must have no live lease. State becomes READY; the **existing**
   relay handles claims, backoff, circuits, sequencing and acknowledgement. Attempts do not
   reset, event bytes/ID never change, and `published_at` retains the first acknowledgement.
   `last_delivery_at` records subsequent acknowledgements (historical records may have NULL
   until a new delivery). Head selection uses delivery state, so acknowledged replays are
   not skipped. Older replayed sequences can arrive late; consumers must keep deduplication.
4. For CONSUMER, only a QUARANTINED receipt with known matching payment and unchanged original
   body can reopen. Invalid/no-ID records without a receipt cannot be re-driven this way.
   Missing retained original bytes, changed bytes, expired/revoked/stale assessments,
   terminal payments, existing decisions or retry tasks and any hold/review are refused.
   A still-invalid correlation rolls back the operation/audit. After reopening, the ordinary
   strict validation, immutable decision binding, current eligibility/funds checks and DB
   fraud gate process the result **in the same transaction**. No synthetic approval is
   created, no retry budget resets, and no APPLIED/RECORDED/IGNORED/DEFERRED receipt is deleted
   or reopened. An infrastructure failure rolls the entire operation back for explicit retry.
5. Verify the audit, inbox/delivery state, workflow and ledger reconciliation. Consumer
   financial effects and audit commit together; terminal replay only republishes an event.
   Keep all identities at least through the approved archive/retention horizon.

Corrected business data requires a new producer event ID and normally a new authorized
assessment generation; it is not a repair under an old ID. Review release/reassessment,
exhausted-job resolution and production operator tooling remain future work. Quarantines
and retry holds never auto-redrive. Database ownership can still bypass ordinary application
controls; separate runtime/schema-owner roles remain existing deployment technical debt.

## Verification

Run from `backend/` with Docker available:

```sh
./mvnw -Dtest=PipelineTelemetryTest,PipelineFailureInstrumentationTest,PipelineLoggingTest,KafkaPipelineHealthTest,ObservabilitySecurityIntegrationTest test
./mvnw -Dtest=FraudResultConsumerIntegrationTest,OutboxPublisherIntegrationTest,KafkaInfrastructureIntegrationTest test
./mvnw clean test
```

All integration checks own disposable PostgreSQL/Kafka containers. No developer data,
Compose services, real policies or admission settings need modification. Full-suite
results are recorded in PLAN.md after verification. No frontend or monitoring server is
introduced by this backend milestone.

Validation recorded on 2026-12-18: final `./mvnw clean test` passed **495 tests**, zero
failures/errors/skips (44 new 6.6 cases). Testcontainers verified V7 migration, real Kafka
publication/recovery and the existing financial/inbox/ledger invariants. V1–V6 checksums,
diff whitespace, documentation format/local links and changed-file secret-pattern checks
passed. No development data was used. Frontend/browser suites were not rerun; there are no
frontend or business HTTP-contract changes. Work is unstaged/uncommitted on
`feature/event-driven-payments`.
