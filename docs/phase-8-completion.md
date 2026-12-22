# Phase 8 completion — Fraud Review and Audit Management

Phase 8 milestones **8.1–8.8 are complete within their educational scope** on
`feature/fraud-review-audit`. **Phase 9 — Security Hardening and DevOps is next, not
implemented by this finalization.** SecurePay handles simulated EUR only, not real money.
Asynchronous admission remains **disabled by default**; completion is not approval for
live cutover, a production policy seed or a production-qualified deployment.

This documentation-only finalization reuses the **2026-12-22 Milestone 8.7** evidence in
[the integration review](phase-8-integration-review.md), recorded in repository checkpoint
`2faf7d7`. No regression suites, model training, containers or application processes were
run for finalization. Fresh checks cover documentation consistency, local links/anchors,
formatting, sensitive information and preservation of non-documentation files.

## Completed milestones

| Milestone | Delivered scope                                                                           | Detailed reference                                           |
| --------- | ----------------------------------------------------------------------------------------- | ------------------------------------------------------------ |
| 8.1       | Review/audit architecture, independent review status and immutable evidence               | [Architecture](fraud-review-architecture.md)                 |
| 8.2       | V9 persistence, automatic pending reviews, safe backfill and canonical append-only audits | [V9 schema](fraud-review-architecture.md#v9-database-schema) |
| 8.3       | Admin decisions, V10 execution intents, fraud-gated posting and bounded durable recovery  | [Decisions and recovery](fraud-review-decisions.md)          |
| 8.4       | Five ADMIN-only REST endpoints, validated filters, pagination and safe DTOs               | [API contract](fraud-review-api.md)                          |
| 8.5       | Admin queue, investigation, confirmation, uncertain-decision recovery and audit UI        | [Frontend guide](../frontend/docs/fraud-reviews.md)          |
| 8.6       | Safe customer lifecycle, progress, bounded refresh and completion invalidation            | [Customer lifecycle](customer-payment-lifecycle.md)          |
| 8.7       | Real-model HTTP/Kafka/PostgreSQL/browser security and financial integrity testing         | [Verified evidence](phase-8-integration-review.md)           |
| 8.8       | Consolidated documentation, completion evidence and Phase 9 handoff                       | This report and [PLAN.md](../PLAN.md)                        |

## Architecture and database

The existing package-by-layer design remains: controllers own HTTP, explicit DTOs/manual
mappers bound exposure, services own authorization/transactions and repositories own
persistence. Python assesses risk and never writes financial balances or ledger entries.
The existing payment acceptance, outbox, inbox and shared ledger engine remain in use.

- **V9** adds `fraud_reviews` and `audit_logs`. A review has one unique payment and its
  same-payment assessment; its UUID equals the assessment UUID. Independent review states
  are PENDING, APPROVED and REJECTED. Accepted REVIEW_REQUIRED processing creates pending
  review/audit metadata atomically. Deterministic backfill discovers only supported
  evidence and records migration-time pending discovery, never historical decisions.
- Final decisions require reviewer identity, a nonblank justification and decision time.
  Canonical audits correlate review, payment, assessment and original result event, with
  actor/role and status snapshots. UPDATE, DELETE and TRUNCATE guards protect audit history;
  final review metadata is immutable. Audit persistence joins the caller transaction.
- **V10** adds `fraud_review_executions`: one audit-linked execution intent per review/payment,
  states READY/RUNNING/HELD/DONE, a monotonic claim budget, due time, lease/token and safe
  error codes. Database gates require canonical human authority and original assessment
  evidence; APPROVED metadata alone is insufficient. V10 does not create historical
  execution authority or approve a policy/cutover.
- Applied **V1–V10 remain immutable**. Original REVIEW_REQUIRED results, hashes, snapshots
  and RECORDED inbox evidence stay unchanged. Human review never fabricates LOW_RISK.

## Decision and recovery transactions

1. Commands derive the administrator exclusively from authentication and check current
   ACTIVE/ADMIN database eligibility under ordered locks. Justification is stripped,
   nonblank and limited to 2,000 characters. One irreversible decision is allowed.
2. Approval commits review, canonical audit and execution intent before triggering the
   existing posting engine. A later infrastructure interruption cannot erase approval.
3. Rejection commits review, audit, rejected payment/workflow, execution disposition and
   `PaymentRejected.v1` outbox together, with no journal. Its safe fixed failure code is
   `FRAUD_REVIEW_REJECTED`; administrator text is never copied into customer results/events.
4. Approved execution rechecks ownership, participant/reviewer eligibility, policy/deadline,
   account status, precise amounts, fresh funds and overflow. Completion atomically commits
   both balances, one balanced journal/two immutable entries, payment/workflow/intent and
   terminal outbox. A valid approval can instead finish as durable business rejection.

Lock order remains payment → shared users in PostgreSQL UUID order → accounts in UUID
order → workflow/assessment/policy → review → execution/audit. The reviewer participates
in sorted user locks. Identical `(review, action, reviewer, normalized justification)`
retries replay; changed tuples conflict. Decision commands do not introduce a separate
Idempotency-Key contract. Transfer/funding keys and canonical fingerprints are preserved.

Claims commit before financial work. A 30-second fenced lease supports crash recovery;
work/disposition transactions have 10-second budgets. Up to three deadlock/serialization
attempts occur within a claim. Five durable claims use 1/5/30/120-second retry gaps before
exhaustion becomes HELD. Stale tokens cannot post or alter reclaimed work. The existing
fraud-result retry worker hosts bounded recovery when enabled by the existing consumer
flag; after-commit kicks and identical authorized retries also use persisted authority.
No path fabricates a JWT, resets budgets, clears holds or bypasses fraud gates.

Every COMPLETED payment has exactly one balanced, immutable two-entry journal; PENDING
and REJECTED payments have none. EUR BigDecimal and lossless JSON/bigint cents preserve
exact money. Customer liabilities reconcile to ledger credits minus debits and simulated
funding reconciles to the clearing asset. Kafka delivery is at least once with stable
identities/deduplication, not an exactly-once transport guarantee. Synchronous funding
remains administrator-only and fraud-exempt.

## API, audit management and frontend

| Endpoint                                     | Contract                                                             |
| -------------------------------------------- | -------------------------------------------------------------------- |
| GET `/api/admin/fraud-reviews`               | Paginated review queue and validated supported filters               |
| GET `/api/admin/fraud-reviews/{id}`          | Payment, original ML evidence, decision and separate execution state |
| POST `/api/admin/fraud-reviews/{id}/approve` | Justification-only authenticated approval                            |
| POST `/api/admin/fraud-reviews/{id}/reject`  | Justification-only authenticated rejection                           |
| GET `/api/admin/audit-logs`                  | Paginated canonical review audit history and supported filters       |

All require current ACTIVE/ADMIN eligibility. Lists default to 20, cap at 100 and use
newest timestamp/UUID ordering. Successful responses are `no-store`. Decisions return
200 and replay metadata; conflicts 409, missing reviews 404 and invalid input 400 under
existing exception conventions. An infrastructure 503 can follow committed approval:
reconcile and retry only the same original command. See the [complete API](fraud-review-api.md).
Audit management is read/investigation, not edit/delete/export or whole-application auditing.

Protected `/admin/fraud-reviews`, `/admin/fraud-reviews/:id` and `/admin/audit-logs`
consume real API data. Investigation shows original probability/threshold/model and
immutable balance snapshots alongside review and execution/payment states. Mandatory
confirmation, duplicate locks, exact original retries, actor-scoped recovery and private
cache cleanup preserve uncertainty through navigation/session changes. Only boolean
reload markers persist; another actor cannot inherit the original retry intent.

Customer transfer results/history/details add safe `lifecycleStatus` values PROCESSING,
UNDER_REVIEW, COMPLETED and UNSUCCESSFUL alongside unchanged financial status. A pending
review maps to UNDER_REVIEW; an approved-but-pending execution remains PROCESSING, not
completed. Customer APIs exclude probabilities, thresholds, model/internal evidence,
reviewer details, justifications and audits. Bounded GET refresh (up to 12 attempts at
five-second gaps) and manual checks never retry financial POSTs. Confirmed completion
invalidates relevant owned balance/transaction queries. Viewing history never clears an
uncertain-payment warning. See the [lifecycle contract](customer-payment-lifecycle.md).

## Verified validation evidence — reused, not rerun

| Milestone 8.7 suite                                                | Passing tests |
| ------------------------------------------------------------------ | ------------: |
| Complete backend, Java 21 (49 classes; zero failures/errors/skips) |           676 |
| Complete frontend (27 files)                                       |           385 |
| Python fraud service, including real Kafka/PostgreSQL integration  |           328 |
| Offline ML regression                                              |            26 |
| Real-HTTP integration                                              |             5 |
| Synchronous browser matrix                                         |            57 |
| Real-model asynchronous/review browser matrix                      |            45 |
| **Total**                                                          |     **1,522** |

Counts include parameterized cases and browser-project repetitions, not 1,522 distinct
business journeys. Lint, strict typecheck, formatting and production build passed in
8.7; initial JavaScript was 494.76 kB (156.69 kB gzip). Warnings remained unsuppressed.

The disposable real-model run passed **26 reconciliation checks with zero discrepancies**,
plus confirmed outbox delivery and cross-database stored-result hash equality:

| Evidence                              | Observed fixture result                              |
| ------------------------------------- | ---------------------------------------------------- |
| Transfers / durable risk assessments  | 80 / 80                                              |
| Payments                              | 103 COMPLETED, 17 REJECTED, 33 PENDING               |
| Balanced journals / immutable entries | 103 / 206                                            |
| Financial outbox events               | 200, all published; risk outbox all delivered        |
| Reviews                               | 23 APPROVED, 10 REJECTED, 32 PENDING                 |
| Execution intents                     | 32 DONE, 1 intentionally HELD after retry exhaustion |
| Append-only audit records             | 98                                                   |

Pending reviews/held work intentionally have no journal. These are isolated fixtures,
not development data or platform statistics. The independent synchronous browser run
also had zero discrepancies (143 payments, 130 journals, 260 entries, 142 outbox events).

Evidence covers real low/high risk, approval/rejection, duplicate/conflicting/concurrent
commands, stale balances and insufficient funds, actual backend SIGKILL, natural lease
expiry/fencing, exhaustion, SQL bypass guards, authorization/privacy, immutable audit,
broker/scorer outages and uncertain frontend outcomes. Two confirmed fixes shipped in
8.7: transfer review-rejection code validation for terminal publication (seven contract
regressions), and payment-link accessible names (two frontend regressions). The detailed
review records test-injector corrections and overlapping-run timeouts followed by an
unchanged standalone pass; finalization does not hide those earlier attempts.

Browsers cover Chromium/Firefox/WebKit desktop and emulated touch phone/tablet, axe
including contrast/applicable WCAG rules, keyboard/focus/navigation and native authenticated
200%/400% Chromium zoom. This is not WCAG certification. Use the existing sequential
[reproduction commands](phase-8-integration-review.md#reproduction); they were not run here.

## Activation boundary and remaining debt

- Keep `TRANSFER_ASYNC_ENABLED=false`; the Kafka/publisher/consumer flags remain opt-in.
  Phase completion does not install a runtime policy, auto-approval seed or live cutover.
  A node flag cannot reverse the one-way database gate or bypass a pending assessment,
  review or hold. Existing approved recovery must still consult all original gates.
- Expired evidence, HELD work, generation advancement/reassessment, legacy metadata-only
  decision adoption and general pending recovery need controlled intervention/design.
  There is no review reopen/cancel/redrive endpoint, retry-budget reset or automatic release.
  Existing poisoned outbox events require controlled audited redrive, not content rewriting.
- Recovery/HA, power-loss, production throughput, backup/restore, restricted DB runtime
  roles, Kafka/TLS/authenticated-cluster and monitoring/alerting qualification remain open.
  Append-only DML guards do not defend against a schema owner disabling triggers.
- Memory-only sessions lack refresh tokens and token-specific logout revocation. Durable
  cross-tab/reload recovery, rate limits, secure admin provisioning and concurrent-registration
  error handling remain debt. Boolean recovery markers are not a support-resolution tool.
- Offset pages can shift; retention/archive/query scaling, account creation idempotency,
  account quotas and operator tooling/dedicated review metrics remain incomplete. No fund
  reservations, fees, reversals or real settlement are supplied.
- Manual screen-reader and physical-device verification remain incomplete. Parallel
  full-stack runner capacity and production accessibility/performance are not qualified.
- The unchanged model uses synthetic PaySim data and is not validated for real banking.
  No retraining or notebook/model/configuration change is part of Phase 8 finalization.

**Phase 9 is the next development phase:** security review, refresh/revocation design,
rate limiting, secure administrator provisioning, CI/CD and operational/monitoring
hardening. Existing containers/metrics are foundations, not missing features to recreate.
Phase 10 deployment feasibility and deployment remain later work. Neither phase starts
in this documentation task. See the [roadmap and debt](../PLAN.md#later-phases).
