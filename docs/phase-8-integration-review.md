# Phase 8.7 — Security and financial integrity review

Verification date: **2026-12-22 UTC**, branch `feature/fraud-review-audit`.
This review extends the existing Phase 7 disposable real-model harness. It does not
qualify a production deployment, enable live asynchronous admission or introduce Phase 9.

## Environment and protection

The harness uses a unique Compose project, disposable financial and risk PostgreSQL
databases, Kafka, the actual Spring Boot backend and the non-root Python fraud container.
Financial and Kafka host ports are random loopback ports. Browser fixtures validate the
project identity and ownership before accessing Docker resources. Only harness-owned
processes, volumes and containers are stopped or removed. Development services/data are
not used. Generated credentials are private test fixtures; traces, screenshots and video
are disabled and printed browser failures redact credentials/tokens.

The existing trusted calibrated Random Forest is mounted read-only, SHA-256 verified at
startup, with version `1.0.0`, policy threshold `0.25` and ordered features `amount`,
`sender_balance`, `recipient_balance`. Its digest remains
`d41ae85a1fd765b2e4381cac3f3610045e62d6fb0de452cb1b4e7864613be747`.
The three notebooks, verified model/metadata and existing MLflow database are checked
against their pre-run hashes. Offline regression fixtures fit only temporary synthetic
models; the verified model is not retrained or replaced.

Only the disposable database receives a test policy and one-way asynchronous cutover.
Default admission stays disabled. Restarting a test node with its admission flag false
does not bypass the database gate or prevent authorized durable review recovery.
Simulated funding remains synchronous and fraud-exempt.

## Test implementation

- `ai-service/docker/review_lifecycle.py` adds real HTTP/model review cases and cross-database
  assessment-byte verification. It is a test helper, not a runtime service import.
- `verify-payment-lifecycle.py --phase8` composes those cases with the original Phase 7
  failure, duplicate, concurrency and real-model scenarios. `--browser` adds the complete
  asynchronous browser matrix; the original command without `--phase8` retains its scope.
- The independent Java SQL reconciliation helper now checks human-review authority as
  well as low-risk authority, without replacing the existing low-risk proof. Additional
  checks correlate reviews, original assessment evidence, canonical audits, execution
  intents, terminal states and lease/retry bounds.
- Browser helpers are shared by the existing asynchronous tests and the new review
  journeys. Persistent payment-progress announcements no longer cause legacy test helpers
  to confuse a settled page with a transient loading state.
- The synchronous full-stack runner now isolates inherited Kafka/fraud/outbox/admission
  settings and uses a private Maven cache (optionally seeded by
  `SECUREPAY_TEST_MAVEN_CACHE_SEED`). This prevents a developer shell's event-pipeline
  flags from contaminating disposable synchronous fixtures.

## Financial and security scenarios

| Scenario                           | Required and observed invariant                                                                                                                                                                                                             |
| ---------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Real low risk                      | Trusted model approval permits exactly one balanced posting after fresh eligibility/funds checks.                                                                                                                                           |
| Real high-risk approval            | Original REVIEW_REQUIRED evidence remains unchanged; one final admin decision, canonical audit and durable execution intent authorize posting. Approval is independent of payment completion.                                               |
| Real high-risk rejection           | Terminal rejection and audit are atomic; balances stay unchanged and no journal exists.                                                                                                                                                     |
| Duplicate requests/results         | Original key/payload and stored assessment bytes replay; conflicting reuse cannot create another posting or decision. Original result redelivery after final review leaves financial/audit cardinalities unchanged.                         |
| Concurrent decisions               | Identical same-admin retries succeed idempotently; competing irreversible actions yield one success and one conflict, with one execution intent and one final audit.                                                                        |
| Stale balances                     | Two genuine high-risk full-balance snapshots are reviewed; after one executes, the other approved payment fails fresh funds validation without overdraft.                                                                                   |
| Process crash                      | SIGKILL occurs inside a test-only journal-trigger pause, after approval/audit and leased claim commit. The financial transaction rolls back. Natural lease expiry permits a different fenced claim and exactly one recovery posting.        |
| Retry exhaustion                   | A test-only transient SQL failure exercises the unchanged 1/5/30/120-second backoff and five-claim budget. Exhaustion leaves a HELD intent; identical decision replay and balanced direct posting cannot release it.                        |
| Authorization/privacy              | Anonymous/customer admin access is denied; current database eligibility is checked; unrelated customer reads return 404. Customer response-field allowlists exclude scores, thresholds, model/internal evidence, justifications and audits. |
| Immutability                       | Audit UPDATE/DELETE/TRUNCATE and final-review rewrites fail; original evidence and canonical creation/final audit records remain intact.                                                                                                    |
| Existing outage/cutover safeguards | Broker/scorer outages, invalid assessments, concurrent spending and node-flag rollback retain durable pending work and cannot activate synchronous fallback.                                                                                |

The crash injector uses short 8/6-second pauses below/around the posting observation
window. An earlier 60-second SQL sleep kept the old PostgreSQL statement locked after
the Java process died and obscured lease observation; shortening this test-only pause
fixed the injector without changing application timeouts or recovery semantics. A separate
harness diagnostic initially attempted ordinary JSON serialization of exact Decimal data;
string-only diagnostic serialization corrected it without changing monetary calculations.

## Confirmed terminal-event publication defect

After all 45 asynchronous browser checks and all 26 SQL integrity checks passed, the
publication drain check found review-rejection events left unpublished. Balances, journals
and immutable decision evidence remained correct; the defect affected terminal delivery.
The strict
`TerminalEventValidator` still allowed only the four pre-review rejection codes. Its
allowlist now also accepts the existing `FRAUD_REVIEW_REJECTED` code for TRANSFER
rejections, while keeping fraud-exempt funding and unknown codes fail-closed. Event schema,
identity, bytes, financial rules and decision semantics are unchanged.

Seven targeted unit cases cover all five supported transfer rejection codes, rejection of
the review code for funding and rejection of an unknown transfer code. The complete
real-model harness requires all financial/risk outboxes to drain; quarantined publication
now reports only grouped event type/state/safe error code counts rather than a generic
wait timeout. No event payload, credentials or administrator justification is logged.
Existing quarantined events outside tests would require the existing controlled, audited
redrive after validation is corrected; this task does not reset or mutate development data.

## Confirmed accessibility correction

The new customer account-history axe check reproduced `label-content-name-mismatch` in
all five browser/device projects: visible “View payment details” was overridden by
`aria-label="View payment UUID"`. The same pattern existed in payment history. Both
accessible names now begin with the complete visible wording and retain the UUID for
context. Two targeted frontend regression cases verify label text, accessible name and
unchanged destination. No money, session or payment execution behavior changes.

A separate WebKit browser failure exposed a test click racing an automatic status update:
the pending manual-check button became disabled and disappeared before the click. That
existing journey now asserts the bounded GET's actual outcome. The new uncertain-customer
journey still requires and verifies explicit manual reconciliation; no automatic financial
retry or recovery-warning clearing was added.

## Fresh validation

| Check                                                                       | Result                                                                   |
| --------------------------------------------------------------------------- | ------------------------------------------------------------------------ |
| Complete backend, Java 21                                                   | **676 tests**, 49 classes; zero failures, errors or skips.               |
| Complete frontend, Node 24.21.0                                             | **385 tests**, 27 files.                                                 |
| Complete fraud-service Python suite, including Kafka/PostgreSQL integration | **328 tests** passed.                                                    |
| Offline ML regression                                                       | **26 tests** passed; three existing warnings retained.                   |
| Existing real-HTTP integration                                              | **5 tests**, four files.                                                 |
| Existing synchronous Playwright matrix                                      | **57 tests** passed.                                                     |
| Expanded asynchronous real-model/browser matrix                             | **45 tests** passed (nine journeys across five browser/device projects). |
| Lint, strict typecheck, formatting, production build                        | Passed.                                                                  |

The synchronous browser database ended with **143 payments, 130 journals, 260 entries
and 142 outbox events**, with zero balance, journal, payment-state or outbox mismatches.
Production initial JavaScript is **494.76 kB (156.69 kB gzip)**; the accessible-name
correction does not change application imports. Existing JVM/agent, JSDOM canvas, ML and
browser color-environment warnings are retained rather than suppressed.

## Final real-model reconciliation

The completed HTTP/Kafka/Python/browser run passed **26 independent SQL reconciliation
checks with zero mismatches**. Every transfer has exactly one durable risk assessment;
backend assessment hashes match the first serialized risk result bytes across the two
separate databases. All financial and risk outbox rows reached confirmed publication or
delivery. Canonical review/audit/intent cardinalities and original ML decision evidence
remain consistent.

- Transfer payments / durable risk assessments: **80 / 80**.
- Payment states: `{ "COMPLETED" : 103, "REJECTED" : 17, "PENDING" : 33 }`.
- Journals / immutable ledger entries / financial outbox events: **103 / 206 / 200**.
- Review states: `{ "REJECTED" : 10, "APPROVED" : 23, "PENDING" : 32 }`.
- Execution intent states: `{ "DONE" : 32, "HELD" : 1 }`.
- Append-only audit records: **98**.

PENDING reviews and the intentionally exhausted HELD intent have no journal. APPROVED
reviews can correspond to completed payments, durable business rejection or held pending
execution; they are never equated with financial completion. Concurrent conflicting decision
winners can change exact approved/rejected totals between runs without changing invariants.

The first complete browser attempt passed 35 of 45 checks; two new assertion mistakes
repeated across five projects caused ten failures. Transaction rows expose a labelled payment
link rather than standalone ID text, and a history-to-details transition must finish before
asserting a unique status. Correcting those assertions allowed subsequent checks to run.
The next attempt passed 39 checks and exposed the confirmed label-in-name issue and a manual-check button race.
After those corrections, all 45 checks passed. No financial or security behavior was
weakened.

## Browser and accessibility coverage

The asynchronous matrix covers Chromium, Firefox and WebKit desktop, a 320-pixel Chromium
emulated touch phone and a 768-pixel WebKit emulated touch tablet. Separate customer/admin
contexts verify lifecycle refresh after decisions and privacy; secondary concurrent contexts
use desktop defaults. Journeys cover review queues/validated filters/pagination,
investigation/model evidence, mandatory justification, duplicate clicks, final conflicts,
correlated audit history and exact account/transaction reads.

Lost decision responses are exercised after the real backend commits. The original actor's
uncertain tuple survives navigation and re-login, remains isolated from a second admin,
and retries exactly the original body. Customer uncertain-payment history does not silently
clear the original recovery marker; explicit reconciliation remains required even after
financial completion becomes visible.

Axe runs WCAG 2 A/AA, 2.1 A/AA and applicable 2.2 AA rules plus best-practice checks,
including color contrast. Browser assertions cover overflow, justification focus,
validation, dialog Tab/Escape, receipt focus and mobile navigation. The separate synchronous
57-test matrix includes authenticated native Chromium 200%/400% zoom and responsive/reflow
coverage. Automated checks and emulated touch are evidence, not a claim of complete WCAG
conformance. Manual screen-reader testing and physical touch-device checks were not run.

The complete backend run includes the existing `FraudReviewDecisionIntegrationTest`,
`FraudReviewApiIntegrationTest`, `FraudReviewFoundationIntegrationTest`,
`FraudReviewMigrationIntegrationTest`, `FraudResultConsumerIntegrationTest` and
`EventDrivenPaymentHttpIntegrationTest`. Together these retain regression evidence for
expired/revoked approvals, account/user eligibility changes, destination overflow,
metadata-only approvals, customer/recovery helper bypass attempts, stale claims/failures,
rollback and immutable final dispositions. The new isolated real-model scenarios add
process-level and browser evidence rather than replacing those tests.

One overlapping-run attempt timed out two WebKit tablet cases (55/57 passed). Running
the complete unchanged synchronous suite alone then passed all 57 in 4.9 minutes, with
unchanged timeouts/retries and zero database reconciliation mismatches. No product defect
was established by those timeouts. Run the full-stack commands sequentially; capacity and
parallel-run qualification remain limitations rather than grounds to weaken assertions.

## Reproduction

Use the pinned dependencies and prerequisites in the root, frontend, fraud-service and ML
READMEs. Docker, Java 21, the frontend browser installations and both Python test dependency
sets are required. Run from the repository root unless a directory is specified:

```sh
cd backend
./mvnw clean test
cd ../frontend
npm run lint
npm run typecheck
npm test
npm run format:check
npm run build
cd ..
python3 frontend/scripts/auth-integration.py --e2e
python3 ai-service/docker/verify-payment-lifecycle.py --phase8 --browser
cd ai-service
python -m pytest -q -m 'integration or not integration'
cd ../ml
python -m pytest -q
```

The real-model runner builds a private backend jar by default; `--backend-jar` can instead
point to a verified current-source build. Its SQL faults are restricted to its own disposable
database. Do not copy test cutover/policy SQL into development or production databases.

## Remaining limitations

No manual-review feature expansion, production cutover, automatic HELD release or reassessment
is introduced. Expired/held assessments remain subject to controlled intervention; changing
a node flag never grants posting authority. This is single-node disposable failure evidence,
not HA, power-loss, production throughput, backup/restore or network/TLS qualification.
Database superuser/DDL trigger bypass is outside append-only DML guarantees.

The frontend application change aligns payment-history/transaction link accessible names with
their visible “View payment details” wording (WCAG label-in-name/voice-control support).
Two targeted unit cases in `frontend/src/pages/History.test.tsx` and the real-browser axe
scan cover this confirmed defect in `PaymentHistoryPage.tsx` and `AccountTransactions.tsx`. No
financial posting rules, dependencies, migrations, Compose defaults, notebooks or verified
artifacts changed. The backend correction only recognizes the already-produced transfer
review-rejection event code at the publication boundary. Existing unit/integration
coverage supplies additional malformed-input, expired-assessment, ownership and recovery-path
regressions; real-browser checks complement rather than replace those tests. Phase 9 is not
started. Changes remain uncommitted and unstaged.
