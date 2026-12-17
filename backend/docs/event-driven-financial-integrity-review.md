# Milestone 6.7 — event-driven financial integrity review

Review date: 2026-12-18. This is verification of an educational simulated payment system,
not approval for real money or live asynchronous cutover. The historical
[Phase 4 review](financial-integrity-review.md) remains a separate baseline.

## Findings and scope

The missing coverage was a single journey joining real HTTP acceptance, real Kafka request
publication, a test-only assessor, real result consumption, atomic posting and independently
reconciled database state. The earlier component tests remain in place. Milestone 6.7 adds
that journey matrix without replacing production components, weakening guards or introducing
a runtime assessor. No confirmed application defect was found in the exercised paths;
application source, dependencies, Docker configuration and Flyway V1–V7 are unchanged.
Review strengthened the direct-SQL regression to attempt balanced entries/balance updates
and assert the specific fraud-gate failure, avoiding an unrelated empty-journal rejection.

Changed implementation files:

- [EventDrivenPaymentHttpIntegrationTest](../src/test/java/com/securepay/integration/EventDrivenPaymentHttpIntegrationTest.java):
  15 real HTTP/Kafka/PostgreSQL scenarios, fault injection, validated operator authentication
  for the internal redrive service, and reconciliation after each scenario.
- [TestFraudAssessor](../src/test/java/com/securepay/integration/TestFraudAssessor.java):
  a test-source-only Kafka reader that constructs explicitly synthetic decisions from the
  actual request envelope. It has no financial database access and is not an application bean.
- [EventDrivenIntegrityAssertions](../src/test/java/com/securepay/integration/EventDrivenIntegrityAssertions.java):
  15 independent read-only SQL mismatch checks, including ledger, request, terminal-event,
  assessment, binding and inbox consistency.

The review, historical-review link and [PLAN.md](../../PLAN.md) document these additions.

## Isolation and execution

The harness owns PostgreSQL 17 and Kafka 4.4.0 KRaft Testcontainers and a Spring Boot HTTP
server bound to 127.0.0.1 on an assigned port. It checks the **exact container JDBC URL**
before every schema reset or bootstrap write. No development data, broker, credentials,
HTTP process or Compose resources are used. Tests run serially against fresh owned schemas;
immutable history is cleared only by dropping that disposable schema, not disabling guards.

Every scenario first verifies fresh migrations seed SYNCHRONOUS mode and no fraud policy.
Three users register and log in over HTTP with generated passwords. Only the test
administrator row is promoted, before login. Customer accounts are created over HTTP.
The harness seeds `test-e2e-policy`/`test-only-assessor` in that schema, then exercises the
real one-way database cutover while a **test-specific** application opt-in is enabled.
There are no legacy pending transfers at this boundary. Production defaults stay off.

The production publisher, Kafka listener, retry worker, transaction boundaries and ledger
posting service are used. Scheduled startup is delayed for these test beans so scenarios
can invoke the existing bounded publisher/worker turns deterministically. Result delivery
uses the actual registered Kafka listener and committed group offsets, not direct calls to
the consumer service. No application bean is mocked. Kafka keys remain payment UUIDs;
request/terminal wire bytes are compared with the persisted immutable transport bytes.

The assessor consumes published PaymentRequested.v1 bytes, copies assessment/request IDs,
generation, fingerprint, accepted version and expected model/policy from that request,
and emits a test-only FraudAssessmentCompleted.v1 through the real Kafka producer.
Duplicates reuse the **same result ID and exact bytes**. The scorer is neither installed
nor usable by ordinary application startup; all fixture classes live under `src/test`.

The internal redrive service still has no public HTTP endpoint. Tests bind a genuine
HTTP-login JWT through the production decoder and current-user converter to invoke the
operator service; they do not fabricate an actor or a background approval identity.

## Journey results

Each row starts with EUR 100.00 in Alice's account and EUR 0.00 in Bob's, unless noted.
Funding and funding replay are exercised over HTTP after cutover in every scenario:
201/COMPLETED for a new key and 200/COMPLETED with the same ID on replay.

| Scenario                           | Verified outcome                                                                                                                                                                                                                                                                                                             |
| ---------------------------------- | ---------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Successful transfer                | HTTP 201/PENDING, no initial journal; published request → LOW_RISK result → COMPLETED; balances 87.66 / 12.34; terminal sequence 2 and booked CREDIT history.                                                                                                                                                                |
| High-risk review                   | REVIEW_REQUIRED leaves public PENDING, balances 100.00 / 0.00 and no transfer journal. A later LOW_RISK result with a different event ID quarantines; review is not promoted.                                                                                                                                                |
| Duplicate result delivery          | Five actual deliveries of the same ID/bytes produce one receipt and one journal; exact EUR 0.01 transfer leaves 99.99 / 0.01.                                                                                                                                                                                                |
| Concurrent HTTP idempotency        | Eight overlapping requests with the same key produce one 201 and seven 200 responses, one intent and request. Changed input is 409; a later normalized replay returns the same completed payment.                                                                                                                            |
| Broker outage and recovery         | Only the owned Kafka container is paused, then unpaused in finally. Acceptance remains durable/PENDING; relay records ACK_UNCERTAIN; funding/replay remains synchronously COMPLETED. After recovery, original request posts once; balances 88.67 / 12.34 after extra funding of 1.01.                                        |
| Consumer financial-effect rollback | A test trigger fails terminal outbox insertion **after financial writes were attempted**. The financial transaction rolls back; only a bound DEFERRED receipt/job commits before offset acknowledgement. Removing the fault lets the existing worker post once; balances 95.44 / 4.56, retry task DONE at attempt 1.         |
| No durable consumer outcome        | A failing inbox trigger prevents both ordinary processing and durable fallback. No receipt/journal commits and the broker offset does not advance. Removing the fault lets the actual listener redeliver and post once; balances 96.79 / 3.21.                                                                               |
| Published request/terminal redrive | Unauthorized customer redrive is denied. Admin request replay preserves first acknowledgement and exact ID/bytes; repeated operator request returns the same audit. Terminal replay publishes the same terminal bytes without another journal/assessment. Two accepted repair audits, balances 93.22 / 6.78.                 |
| Real broker quarantine and repair  | Temporarily lowering the owned request topic's message-size limit makes Kafka reject the valid request; the relay quarantines it without posting. Restoring the original topic setting and audited redrive reuses the event and completes once; balances 94.57 / 5.43.                                                       |
| Concurrent spending                | Two overlapping HTTP EUR 80.00 intents are accepted against EUR 100.00. Actual approved-result consumption yields one COMPLETED and one durable INSUFFICIENT_FUNDS rejection; balances 20.00 / 80.00.                                                                                                                        |
| Opposite-direction transfers       | Both accounts start funded at 100.00. Concurrent HTTP intents of 15.37 and 9.12 complete through Kafka with exact balances 93.75 / 106.25 and no deadlock failure.                                                                                                                                                           |
| Expired assessment                 | The test waits for the real database deadline (30-second test-only timeout). An otherwise valid LOW_RISK result is IGNORED/TECHNICAL_HOLD, cannot post or be redriven, and leaves 100.00 / 0.00. No clock or immutable deadline is rewritten.                                                                                |
| Funds change before posting        | EUR 80.00 and EUR 30.00 intents are both accepted while balance is 100.00. After the first posts, approval of the second produces REJECTED/INSUFFICIENT_FUNDS with no journal. No initial reservation is assumed.                                                                                                            |
| Fraud-gate bypass resistance       | The authenticated legacy posting wrapper returns PENDING without approval; a balanced direct-SQL completion fails specifically at the fraud gate and rolls back. A wrong fingerprint quarantines without holding a healthy workflow. A fresh correctly correlated result can complete; one-way cutover rollback is rejected. |
| HTTP compatibility/security        | Missing credentials 401, admin/customer role separation 403, foreign source/history 404, missing idempotency key and fractional cents 400. Public DTO field allowlists are preserved. Pending payment history is visible while unposted transaction history stays empty.                                                     |

## Independent financial verification

After stopping the consumer and draining the ordinary outbox/diagnostic relay, every
scenario runs all 15 SQL mismatch checks. They do not modify balances or create repair
entries. The checks verify:

1. Every customer balance equals ledger credits minus debits, stays nonnegative and is EUR.
2. Total customer balances equal completed simulated funding and the clearing asset's
   net debits. Transfers cannot create or destroy aggregate customer money.
3. Exactly one journal belongs to each COMPLETED payment; PENDING/REJECTED have none.
4. Each journal has exactly two entries with debit and credit totals equal to payment amount.
5. Debit/credit accounts and exact amounts match funding/transfer direction and currency.
6. Exactly one terminal event exists per terminal payment, none per pending payment.
7. Terminal payload amounts, accounts, type, status, failure code and version match payments.
8. Every accepted transfer has its current workflow/assessment and one matching request event.
9. Request bytes contain the persisted financial inputs, fingerprint and accepted version.
10. Every terminal transfer has a consumed, timely LOW_RISK assessment with bound exact hash,
    matching APPLIED inbox effect and terminal workflow state.
11. Terminal causation identifies the bound fraud-result event.
12. Stored bytes match their SHA-256/envelope and requests/terminal events use typed topics.
13. Payment event sequences are contiguous.
14. No committed PROCESSING receipt exists; APPLIED/DEFERRED require a durable effect/job.
15. Simulated funding has no fraud workflow or assessment request.

The harness separately checks no unfinished business publication remains. Retained
quarantine diagnostics do not imply another business event or a financial posting.
Observed scenario mismatch counts: **zero**. Existing full-suite tests retain the stronger
direct-SQL immutability/sealing checks, detailed malformed/model/generation cases, deferred
budget/hold handling, and lower-level parallel posting/crash-window regressions.

## Reproduction and verification

From `backend/`, with Docker available:

```sh
./mvnw -Dtest=EventDrivenPaymentHttpIntegrationTest test
./mvnw clean test
```

Focused verification: **15 tests passed**, no failures/errors/skips. Final
`./mvnw clean test`: **510 tests passed**, zero failures/errors/skips, including all
15 final-version event-driven HTTP journeys and the existing 495-test regression baseline.

Across the 15 separate fresh-schema scenarios, the reconciled end states totaled **35
payments, 30 journals, 60 entries, 50 business outbox events, 19 inbox receipts and 3
accepted redrive audits**, with **zero reconciliation mismatches**. These totals combine
isolated scenarios; they are not one persistent database or production dataset.
All 225 scenario/SQL-check combinations passed. V1–V7 checksums, diff whitespace, new-review/
PLAN formatting, local-link targets and changed-file credential-pattern checks passed.
The fixture assessor is absent from `target/classes`; no runtime approval path was added.
All work remains unstaged/uncommitted on `feature/event-driven-payments`. Credentials/tokens are redacted; summaries
print only scenario names and counts. Fault settings and owned containers are restored/
closed through finally/test lifecycle cleanup.

## Remaining limits and readiness

- This is not a real fraud-model integration: model provenance, Python job/result durability,
  actual decision quality and risk-service semantic deduplication remain Phase 7 work.
- No production cutover was performed or authorized. Real assessor readiness, broker TLS/
  ACLs, deployment/schema-role separation, operating procedures and coordinated drain/
  legacy-pending conversion must be verified before any live admission change.
- Broker pause and topic-limit rejection exercise real transport failures, not replicated
  failover, broker disk loss or every process-kill window. SQL trigger faults verify database
  rollback/ack boundaries without killing PostgreSQL or an application process.
- Concurrent HTTP requests and the three-partition listener cover overlapping intents;
  partition placement can serialize individual result deliveries. These tests are not a
  deterministic enumeration of all transaction interleavings or a production load benchmark.
  Existing direct parallel ledger tests remain part of the full suite.
- Expired/review/held work is deliberately not auto-approved or reset. Reassessment generation,
  review release/UI, production operator tooling, archival and backlog admission remain debt.
- API states deliberately hide internal review/technical stages behind PENDING. No reservations,
  reversals, fee/split postings, new endpoints or frontend functionality are introduced.
- Frontend/browser suites are not rerun in this backend-only milestone; they remain required
  as part of a separately approved live full-stack cutover qualification.
