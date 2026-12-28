# SecurePay — Development Plan

## Current milestone — Phase 10: Deployment

**Core app deployed to CSC Rahti on 26 December 2026** at <https://securepay.samirbk.dev>:
web, API and PostgreSQL over TLS with a Let's Encrypt certificate.

**Fraud flow deployed on 27 December 2026:** Kafka, the fraud service and its database, then
the maintainer-approved one-way cutover of the demo database to asynchronous transfers with
policy `demo-v1`. Verified by the maintainer on the live site: a normal transfer completed,
and a held transfer was approved and completed. Rejection was not tried there. A manual dump
was taken before the cutover; restore was rehearsed locally only. No automatic backups.

See [deployment notes](docs/rahti-deployment.md). Remaining: decide how visitors can see the
admin review side, automatic backups, fraud-image exceptions expiring 22 January 2027, and
portfolio material.

## Completed milestone — Phase 9.7: Final regression and Phase 9 finalization

**Phase 9 is complete (26 December 2026): 9.1–9.7 are validated locally, CI and CodeQL pass on
`main`, and images are published to GHCR.** 1,605 tests pass (Java 736, React 391, fraud 334, ML 26, HTTP 6,
browser 112), plus 34 infrastructure checks, with zero reconciliation mismatches. Monitoring
images are rebuilt from pinned source and pass the gate; one unsigned Grafana plugin is an
approved trade-off. Fraud exceptions expire 22 January 2027. See
[Phase 9 completion](docs/phase-9-completion.md).

See [security architecture](docs/security-architecture.md), [session implementation](docs/authentication-sessions.md)
and [9.3 operations](docs/api-security-and-deployment.md).
V11 adds durable session authority/hashed refresh credentials. Short JWTs, rotation/reuse
revocation, secure cookie/CSRF endpoints, frontend renewal/restoration and session switching
preserve payment recovery and financial/fraud controls. Async admission remains disabled.
Focused validation is recorded below; full regression is reserved for 9.7.

**Baseline integration gate B0 — resolved:** `feature/security-devops` was created at
`e68bfec` (Phase 7 merge) and had not incorporated `main`/`origin/main` at `c059d27`
(PR #5). That merge has parents `e68bfec` and the complete Phase 8 head `8550c30`.
After fetching origin and verifying matching main/Phase 8 trees, this branch was
fast-forwarded to `c059d27`, preserving all 34 intervening commits. V9–V10 and the complete
review/audit/execution/API/UI/tests/docs baseline are present. No reset, branch deletion,
history rewrite, new functionality or push was required. Saved Phase 9 documentation was
restored and reconciled with Phase 8 completion; it remains uncommitted and unstaged.
Future schema changes follow integrated V10; the historical 1,522-test/26-check result is
recorded baseline evidence, not a regression suite rerun during integration.

Priorities: preserve the integrated B0 baseline; address source-confirmed missing server session termination and
application anti-abuse limits; separate financial runtime/migration authority; qualify
TLS/service identities/ACLs, browser policies, secret/artifact provenance, CI and operating
recovery. Current-user/role/owner checks, exact money, ledger constraints, fraud gates,
original intents, inbox/outbox and bounded/fenced recovery must not be weakened.

9.1 was source/document inspection only; its historical no-runtime-change statement applies
to that milestone. 9.2 now adds application code, V11 and focused tests. Neither milestone
claims production qualification. Original Phase 8 checkpoint narratives retain their historical scope.

## Finalized Phase 9 roadmap — seven milestones

| Milestone | Scope                                                       | Status / acceptance criteria                                                                                                                                                                                          |
| --------- | ----------------------------------------------------------- | --------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| 9.1       | Security architecture and threat modelling                  | Design complete; classify threats, evidence, trust boundaries and remaining risk against applicable ASVS/API guidance.                                                                                                |
| 9.2       | Authentication and session management                       | Implemented; V11 durable sessions/digests, short JWTs, rotation/reuse/revocation, CSRF/cookies, frontend restoration and isolated focused evidence.                                                                   |
| 9.3       | API security, rate limits, database permissions and secrets | Implemented within local/controlled deployment scope; see focused evidence below. Admin CLI/audit, strict JSON/errors/headers, bounded budgets, runtime grants and deployment validation.                             |
| 9.4       | Docker hardening and GitHub Actions CI/CD                   | Implemented; multi-stage non-root images, isolated permission-aware Compose, Nginx proxy and gated versioned GHCR publication. Fresh evidence below.                                                                  |
| 9.5       | Security scanners and supply-chain finding triage           | Implemented gates/Dependabot/SBOMs; local source and patched backend/frontend image scans pass. Fraud follow-up reduces blockers to 53 HIGH / zero CRITICAL on AMD64 and ARM64; hosted CodeQL/GHCR remain unverified. |
| 9.6       | Monitoring, observability and security-gate adjustment      | Opt-in protected Prometheus/Grafana, bounded app metrics, correlation/redacted logs and reviewed expiring exceptions implemented; validation and remaining image blockers below.                                      |
| 9.7       | Integrated security validation and Phase 9 completion       | Complete: full regression, reconciliation, image gates, hosted CI/CodeQL and GHCR publication. See [report](docs/phase-9-completion.md). |

This consolidation combines the previous API/browser scopes (old 9.3/9.4), data/service-trust
scopes (old 9.5/9.6), and container/CI scopes (old 9.7/9.8); operations and final validation
move from old 9.9/9.10 to 9.6/9.7. Administrator provisioning and step-up remain in 9.3,
not unimplemented claims inside 9.2. No security requirement or financial gate is discarded.
Acceptance details: [security architecture §6](docs/security-architecture.md#6-finalized-phase-9-milestones-and-acceptance-criteria).
Dependencies: 9.2 → 9.3; 9.4 informs 9.5; 9.6 qualifies operation; 9.7 validates the whole phase.

### 9.2 focused implementation evidence

- V11 only: session ownership/role/expiry/revocation, digest history and one active credential.
- Session locking serializes rotation/logout/reuse; database failures roll back token consumption.
- JWT `sid` is checked with current DB eligibility/session authority on every bearer request.
- CSRF, explicit Origin/CORS and Secure/HttpOnly/Strict cookies protect auth mutations.
- Frontend memory JWTs renew/restore; genuine switches fence stale work and clear private caches.
  Financial POSTs are never automatically retried; unresolved original-intent safeguards remain.
- Validation results: **161 backend tests** (45 auth/config/JWT + 116 affected
  payment/review/lifecycle/observability/HTTP tests), **82 focused frontend tests**, **6 real-HTTP
  integration checks** and **3 Chromium journeys**, all passing with no failures/skips.
  Browser journeys verify restoration/rotation/logout, automatic renewal/concurrent tabs,
  expired-session cleanup and retained uncertain-payment markers. The isolated final browser
  database contained 8 payments, 5 balanced journals, 10 entries and 7 outbox events with
  zero balance/journal/payment-state/outbox reconciliation mismatches. V10 → V11 upgrade
  preserves existing identity/zero-balance account/ledger data. Rotation failure rolls back
  consumption; concurrent replay cannot leave an active compromised family. Encoded auth
  paths and invalid CSRF are covered. Lint (zero warnings), typecheck, Prettier and production
  build pass. Existing Mockito/JDK agent notices and Playwright color-environment notice
  remain unsuppressed. No full regression, Kafka/AI/ML suite or production TLS/browser-matrix
  qualification was run in 9.2.
- No new dependencies, runtime infrastructure, development data changes or async activation.
  See [limitations and exact configuration](docs/authentication-sessions.md).
- Commit review additionally verified that both documented AUTH_SESSION lifetime variables override defaults; its five configuration tests pass. Changes are grouped into related commits at the user's request; full regressions remain deferred to Phase 9.7.

### 9.3 focused implementation evidence

- Lightweight bounded in-memory peer/auth/actor budgets, safe 429 and Retry-After; no Redis/gateway.
- Body/parser bounds, unknown/duplicate JSON rejection, sanitized 401/403, API CSP/referrer/permissions
  headers, exact CORS and existing session/CSRF protections. Client actor/reviewer fields return 400;
  valid commands still derive the actor exclusively from JWT. Concurrent registration returns 409.
- Offline `migrate` and `provision-admin` commands; V12 append-only provisioning evidence. Existing
  V1–V11, financial audit and fraud rules remain unchanged. No historical admin decisions invented.
- Explicit limited runtime grants and controlled new-database provisioning; deployment startup
  denies owner/superuser/membership/unsafe privileges and migration secrets in runtime.
- External env/file secret loading, redacted DTOs, sanitized failures, deployment TLS and SASL_SSL
  configuration. Existing Compose services/volumes/ports remain unchanged; async stays disabled.
- Validation: **172 distinct targeted backend tests** across focused runs (7 limiter/filter,
  11 secret/transport, 10 auth service, 5 API boundary, 3 real-chain rate limits, 18 sessions,
  9 authentication, 1 restricted-runtime financial/permission, 1 real role/bootstrap/management,
  34 payment API, 49 review API and 24 funding tests), all passing, zero failures/errors/skips.
  **6 real-HTTP frontend/backend checks pass**, now using actual private DB/JWT secret files.
  Financial reconciliation reports zero mismatches: balances 87.66/12.34 EUR, four balanced
  journals/eight entries/six outbox events, one unposted pending transfer. Packaged CLI
  checks verify all 12 migrations and one audited administrator in a fresh database without
  HTTP startup; invalid input exposes no secrets. Targeted Maven packaging,
  documentation formatting/links, Python syntax and Git diff checks pass. Existing Mockito/JDK
  notices remain unsuppressed. No full regression or live remote TLS/ACL qualification is claimed.
- Commands: targeted Maven security/auth tests, payment/review/funding tests, real PostgreSQL
  management/permissions tests, and `python3 frontend/scripts/auth-integration.py` against disposable
  PostgreSQL/actual backend/Vite. Full backend/frontend/Kafka/Python/ML/browser regression is
  reserved for 9.7; no live TLS/ACL/load or existing-development database changes are claimed.
- Limits: per-process budgets/restarts/NAT aggregation, manual database ownership/credential rollout,
  trusted operator/migrator authority, no MFA/step-up/session UI, remote host/TLS/ACL/rotation and
  restore qualification remain later scope. See [operating guide](docs/api-security-and-deployment.md).
- Related implementation, tests and documentation are committed separately at the user's request; no push is performed.

### 9.6 implementation evidence

Existing Micrometer/Actuator/pipeline metrics are reused; a profile/overlay adds internal
Prometheus and a minimal loopback/authenticated Grafana with three provisioned dashboards.
Payment/review state gauges read committed DB aggregates; bounded Python inference/Kafka/
recovery metrics include acknowledgment only after offset commit. Dedicated file scrape
credentials authorize no financial API. Allowlisted JSON logs and scoped UUID correlation
omit credentials, customer data, bodies and exception text. Async stays disabled.

Exactly 53 unfixed HIGH matches per fraud architecture are reviewed, version-scoped and
expire on 22 January 2027. CRITICAL, fixable HIGH, new/unreviewed findings cannot be excepted.
New monitoring images are scanned and gate publication too, with no exceptions; unresolved
fixable monitoring findings remain a release blocker. No full regression, deployment or model
change. Operating/paired-restore/HA qualification is carried into 9.7 or later explicit work.
See [monitoring operations and evidence](docs/monitoring-and-observability.md) and
[per-advisory exception review](docs/security-exceptions.md). Local evidence: 50 distinct targeted backend tests, 184 Python tests and 33 infrastructure
checks pass; protected scrape/dashboard/real-model Kafka smokes and zero-discrepancy financial
checks pass. Native fraud scan accepts exactly 53 reviewed unfixed HIGH matches. Monitoring
images still have 12 (Prometheus) and six (minimal Grafana) fixable HIGH matches; they are not
excepted and block publication. Hosted/AMD64-current/full regression remain unverified.
Earlier 9.5 results below are historical checkpoints; their empty-policy/blocker statements describe that point in time.

### 9.5 focused implementation evidence

CodeQL security-extended Java/JS/TS/Python, Trivy source/config/resolved Python and dual-
architecture image gates, CycloneDX SBOMs and weekly Dependabot are configured in existing CI.
Publication verifies and loads exact scanned archives instead of rebuilding; all validation and
security matrices must pass. Exceptions are exact, owned, justified and expire within 90 days;
none currently exist. Secrets always block. CI's disposable smoke now explicitly selects its
synthetic model so a fresh checkout does not require the ignored verified artifact.

Local evidence: 28 infrastructure/security policy tests and 31 targeted backend tests pass;
Maven package and actionlint pass. Patched-container HTTP/session/financial and fraud
readiness/fail-closed smoke passes: two balanced journals, four entries, two outbox events,
zero discrepancies, using disposable resources and synthetic fixtures. Source/config scans find zero findings. Existing local Python
environment has seven lower-severity findings, zero blockers. AMD64 image builds and SBOMs
succeed: backend HIGH/CRITICAL 23→0, frontend 9→0, fraud 148→89 (87 HIGH, two CRITICAL,
no available fixed versions). All available same-release OS fixes applied; Java patches are
Tomcat 11.0.29, Snappy 1.1.10.9 and LZ4 1.11.4. No model or ML dependency change. Remaining
fraud findings block publication, with no blanket exclusions or unnecessary distribution major
upgrade. Hosted CodeQL/Dependabot/GHCR and ARM64 scans are not locally verified. No full
regression or deployment. See [security scan evidence and release blockers](docs/security-scanning.md).

### 9.5 fraud-image remediation follow-up

The initial 89 HIGH/CRITICAL findings above were all Debian OS packages: five in the
inherited Debian root layer, nine in Python's native-dependency layer and 75 last changed
by apt upgrades (including 68 Kerberos matches). The official digest-pinned Python 3.12.16
Trixie base removes those Kerberos OS dependencies; runtime pip is removed from both Python
installations. Model/ML/Kafka/PostgreSQL dependency versions and trusted artifacts are unchanged.
Both AMD64 and ARM64 build and rescan at **53 HIGH / zero CRITICAL**; release remains blocked,
with no exceptions. 168 focused fraud tests and real-model Kafka/PostgreSQL/restart/crash
verification pass. Six model cases match the original image on both new architectures within
1e-12, including low-risk and review outcomes. See [package/layer inventory and remaining
resolution work](docs/fraud-container-security.md). No full regression or async cutover.

### 9.4 focused implementation evidence

- Digest-pinned multi-stage backend/frontend images and retained hardened fraud image; all use
  non-root users and health/readiness probes. Frontend serves production assets through same-origin
  Nginx without leaking cookies/forwarding identity. Target images support amd64 and arm64.
- Explicit new-project Compose overlay: first-volume role bootstrap, one-shot migration, runtime-only
  secrets, read-only/capability-limited apps and private database network. Existing base development
  ports/volumes are preserved. container-local retains role checks, loopback-only origins and no
  runtime migration authority; strict deployment mode cannot be overridden by combining profiles.
- CI parallelizes Java/React/fraud/offline-ML/container validation with dependency caching and full
  SHA-pinned actions. Only successful non-fork main pushes can publish versioned GHCR multi-arch
  images; no PR write authority or deployment secrets. No Rahti or 9.5 scanners implemented.
- Confirmed integration fix: Hibernate bank writes included unchanged status beyond the narrow
  runtime grant. DynamicUpdate preserves column restrictions, exact balances and optimistic locking.
- Fresh validation: **36 targeted backend tests**, **5 infrastructure contract tests** and
  **1 selected offline ML test** (25 deselected) pass. All 3 images build on native ARM64 and
  for AMD64; AMD64 JVM/Nginx/Python imports pass. Both pinned verified-model and synthetic
  fresh-checkout container smoke paths pass: same-origin auth/refresh/logout, CLI admin/account
  setup, funding, transfers/replay, ownership/history and model readiness/missing-model 503.
  Each run reconciles 2 journals, 4 entries and 2 outbox events with zero mismatches; artifacts
  remain unchanged. actionlint 1.7.12, YAML/Compose resolution, dependency compatibility,
  Python syntax, documentation format/links and diff/secret-boundary checks pass. No broader
  regression is claimed; an initial private-cache permission warning was fixed through cache placement.
- Configured CI component suites have not been remotely run/published during this local implementation task.
  Full combined backend/frontend/HTTP/browser/Kafka/Python/ML regression remains the 9.7 exit gate.
- Remote TLS/ACL/ingress, image publication permissions, hosted CI behavior, restore/load and
  actual deployment still require qualification; no live cutover is approved. The local overlay is
  explicitly plaintext/loopback rather than a production TLS stack. Earlier data/service-trust
  qualification requirements remain release blockers in later operating/final review work.
- See [setup, workflow and validation guide](docs/containers-and-ci.md). Related images, Compose/runtime changes, CI/tests and documentation are committed separately at the user's request; no push is performed.

## Completed Phase 8 baseline — integrated from main

**Phase 8 — Fraud Review and Audit Management is complete (8.1–8.8).** See the
[completion report](docs/phase-8-completion.md) for the architecture, V9–V10, admin
service/API/UI, customer lifecycle, financial guarantees and technical debt. The milestone
table there records every completed deliverable. Phase 9.1 security architecture is now
documented above; 9.7 is recorded above. Phase 10 deployment is later scope.

**Final evidence: 1,522 passing tests and 26 successful reconciliation checks with zero
discrepancies**, reused from the verified 2026-12-22 Milestone 8.7 result below. Counts are
676 backend + 385 frontend + 328 fraud-service + 26 offline ML + 5 HTTP + 57 synchronous
browser + 45 asynchronous browser tests. No regression suite was rerun for this
8.8 documentation-only finalization. Fresh checks validate documentation, local links,
formatting, sensitive information and non-documentation preservation.

Asynchronous admission remains disabled by default; no live cutover/policy seed, automatic
fraud approval or production qualification is supplied. Python never writes financial data;
review APPROVED and execution DONE never imply payment COMPLETED. V1–V10, runtime code,
configuration, notebooks and model artifacts remain unchanged by finalization.

Sections recording earlier milestones/checkpoints preserve their dated historical scope;
old milestone exclusions are not current feature gaps. The roadmap and debt below describe
the present scope. Documentation changes remain uncommitted and unstaged.

## Completed milestone — Phase 8.7

The [security and financial integrity review](docs/phase-8-integration-review.md) extends
our existing isolated real-model HTTP/Kafka/Python harness and browser matrix through the
complete fraud review lifecycle. Genuine high-risk results exercise admin approval/rejection,
identical/conflicting/concurrent decisions, fresh funds checks, actual backend SIGKILL and
natural lease-expiry fencing, unchanged bounded retry exhaustion and fail-closed HELD work.
Original ML evidence, final audits, execution intents, balances, journals and both outboxes
are reconciled without using development data or retraining the trusted model.

**Verified 2026-12-22 UTC:** complete backend **676 tests** (49 classes, zero failures/errors/
skips), frontend **385 tests** (27 files), fraud service **328 tests** (including disposable
Kafka/PostgreSQL), offline ML **26 tests**, real HTTP **5 tests**, synchronous browser **57
tests** and expanded real-model asynchronous browser **45 tests** passed. The real-model
run passed **26 SQL financial/review reconciliation checks with zero mismatches**, plus
cross-database assessment-byte equality. The independent synchronous browser database also
had zero reconciliation mismatches. Lint, strict typecheck, formatting and production build
passed; initial JavaScript remains 494.76 kB (156.69 kB gzip).

Test infrastructure fixes distinguish persistent progress announcements from loading,
match actual transaction links and await completed page navigation. The synchronous runner
isolates inherited event-pipeline flags and private Maven caches. The frontend correction
aligns payment-link accessible names with their visible labels, backed by two new unit
cases and browser axe checks. A confirmed backend validator omission also blocked
publication of the existing transfer
review-rejection code; its narrow allowlist correction adds seven contract regressions.
No dependency, migration, Docker default or financial rule change was needed. V1–V10,
notebooks, model/metadata and existing MLflow data remain unchanged; asynchronous admission
stays disabled by default. Phase 9 is not started. Changes remain uncommitted and unstaged.

Automated axe/contrast, keyboard/focus, three desktop engines, emulated touch/reflow and
authenticated native zoom provide browser evidence; manual screen-reader/physical-device,
HA and production deployment qualification remain open. See the review for commands,
exact financial totals, failed-attempt corrections and the limits of these guarantees.

## Completed milestone — Phase 8.6

The [customer payment lifecycle](docs/customer-payment-lifecycle.md) adds safe server-derived
PROCESSING/UNDER_REVIEW/COMPLETED/UNSUCCESSFUL presentation alongside unchanged financial
status. Ownership is checked before batched pending-review projection; no model/admin
evidence is returned. Transfer response projection preserves post-commit recovery metadata.
Frontend results/history/details retain exact-money parsing, original intent semantics and
session isolation while adding accessible progress, up to 12 automatic GET refreshes with
five-second gaps, manual fallback and owner-scoped completion invalidation. History views
never clear uncertainty markers or retry financial POSTs.

Runtime financial services, review execution, V1–V10, Docker/configuration defaults and
asynchronous admission remain unchanged.

**Verified 2026-12-21 UTC:** 102 targeted backend tests passed; the complete Java 21
backend suite passed **669 tests in 49 classes**, zero failures/errors/skips (19 new cases).
The real PostgreSQL/Kafka/HTTP regressions retain exact response-field allowlists with only
the safe lifecycle addition, and verify processing/review/completion transitions alongside
existing financial integrity. New persistence/API tests cover ownership, privacy, approved
but pending/held work, insufficient funds, replay, batch projection and recovery metadata
when a response read fails after posting commits.

The complete frontend suite passed **383 tests in 27 files** (22 new cases) on Node 24.21.0.
Lint with zero warnings, strict type checking, full formatting and production build passed.
Tests cover legacy/new DTOs, contradictory metadata, exact money, bounded GET budgets,
terminal/error/unmount cancellation, ownership/session isolation, completion invalidation,
review progress and unchanged original-intent warnings/retries. A reproduced late refresh
failure could pause a new same-actor session; an active-session fence and regression test
fix that issue. Existing compiler/JVM-agent and JSDOM canvas warnings remain unsuppressed.

Source/resource preservation, documentation links/formatting and sensitive-data checks
passed. No new Playwright/full-stack customer-browser or Python run is claimed; backend
HTTP/Kafka tests and frontend JSDOM tests are distinct evidence. Timer-driven checks are
bounded, not a global rate limit or completion deadline; manual reconciliation/recovery
still applies to uncertain, held and expired work. Changes remain uncommitted/unstaged.

## Completed milestone — Phase 8.5

The [admin review frontend](frontend/docs/fraud-reviews.md) adds protected lazy-loaded
queue, investigation and audit routes with real API reads, supported validated filters,
server pagination and responsive shared UI. Original ML evidence, exact monetary values,
review decisions, execution state and payment lifecycle remain separate. Confirmation
dialogs require a Java-compatible normalized justification and retain the original
review/action/reason for actor-scoped explicit retries after uncertain outcomes.
Synchronous submission locks, session-bound cache invalidation, private query keys and
boolean-only reload markers prevent unsafe replacement or cross-user recovery exposure.

Backend business logic, migrations, Docker and default-disabled asynchronous admission
are unchanged by 8.5.

**Verified 2026-12-21 UTC, Node 24.21.0:** all **361 frontend tests in 25 files** passed,
including **49 new review cases** across API/schema, provider/session and page suites.
Lint (zero warnings), strict TypeScript, complete frontend formatting and production build
passed. Review pages remain lazy-loaded; the initial build entry is 494.41 kB (156.53 kB gzip).
Automated mobile axe checks (excluding visual contrast), keyboard validation focus, idle
dialog cancellation and post-decision outcome focus passed. JSDOM's existing canvas
limitation warning is retained. Confirmed fixes cover select clearing, exact fractional
filter ranges, malformed-date refinement exceptions and focus loss after a decision dialog
closes; each has regression coverage. Session switching, original-payload explicit retries,
concurrent submission locks, safe error/justification rendering and cache invalidation
are covered without automatic POST retries.

No new live-HTTP/full-stack/browser, screen-reader, visual-contrast, backend or Python
verification is claimed for this frontend-only milestone; the prior 8.4 backend result
remains separately labelled below. Reload retains only boolean markers, not retry payloads;
held/expired workflows and unsupported historical decisions require existing controlled
intervention. Documentation links, scope and sensitive-data checks passed. All changes
remain uncommitted and unstaged.

## Completed milestone — Phase 8.4

The [administrator review API](docs/fraud-review-api.md) adds five ADMIN-only endpoints:
review queue/details, approve, reject and canonical audit history. It delegates decisions
to Phase 8.3 without new financial paths or migrations. Reads use current database-backed
eligibility, bounded pages, validated typed AND filters and deterministic timestamp/UUID
sorting. Explicit no-store DTOs expose original assessment/model/score/threshold/snapshots,
review decisions and separate payment/workflow/execution state without internal hashes,
leases, database roles or raw event data. Identical decisions return 200/replay metadata;
conflicts return 409, missing reviews 404 and invalid input 400 under existing conventions.

Default asynchronous admission stays disabled; no frontend, redrive, reassessment or
legacy-intent adoption is added. Existing uncommitted Phase 8.3 work is preserved.
**Verified 2026-12-21 UTC:** the targeted REST/decision/payment run passed **119 tests**
(49 new REST cases, 36 review-decision and 34 existing payment API cases). The complete
Java 21 backend `clean test` passed **650 tests in 47 classes**, zero failures/errors/skips.
Tests use disposable PostgreSQL 17 and, where required by existing regressions, Kafka.
New coverage includes real JWT security, stale/deleted/suspended administrators, typed
filters/date boundaries, pagination, exact maximum-size money in JSON, safe field exposure,
strict text justification, duplicate/concurrent/conflicting decisions, pending/held
execution and insufficient funds after approval. Jackson numeric-to-string coercion was
reproduced and prevented locally in the decision request DTO; whitespace normalization
matches the service. Existing 401/403 security conventions were preserved.

V1–V10, resource/configuration defaults and existing financial/recovery source are unchanged
by 8.4. Documentation formatting/local links and changed-file secret/path checks passed.
Existing dependency deprecation/JVM agent warnings remain unsuppressed. No frontend,
Python or new live-browser verification was run for this backend API-only milestone.
Offset pagination can shift across requests; held/expired work, old metadata-only decisions
and activation retain the existing operational limits. Changes remain uncommitted/unstaged.

## Completed milestone — Phase 8.3

`FraudReviewService` now owns authenticated current-admin approval/rejection commands.
Review identity/status/reviewer/normalized-justification retries are idempotent and final;
conflicting reuse is rejected. Approval plus canonical audit/execution intent commits
before the existing posting engine is triggered. Rejection atomically commits its review,
audit, payment/workflow rejection and existing terminal outbox without a journal.

Forward-only V10 is necessary to separate human authority from immutable ML evidence.
It adds durable fenced execution intents and extends posting gates without changing the
LOW_RISK predicate or original assessment/inbox. The existing bounded retry worker hosts
recovery; all paths retain fresh ownership, eligibility, funds and precision checks.
No legacy decision/policy/verdict is promoted or seeded. V1–V9 and default-disabled
admission are preserved. No REST or frontend features are included.

**Final verification:** 54 targeted tests and the complete Java 21 backend suite of
**601 tests in 46 classes** passed, zero failures/errors/skips (40 additions over the
561-test foundation). Coverage includes current-role replay denial, concurrent decisions,
exact retries/conflicts, after-commit interruption, rejection/audit/outbox rollback,
insufficient funds/overflow, fresh ownership/eligibility/policy, expiry, SQL bypass guards,
stale-lease fencing, exhaustion and V9-to-V10 history preservation. A stale disposition
could otherwise hold reclaimed work; live-token/lease/row-count fencing fixes it.
Existing JVM agent warnings remain. Frontend/Python/browser suites were not rerun;
their code and public JSON/event contracts are unchanged. V1–V9 and model/notebook hashes
were verified unchanged; all test resources are disposable.
See [transaction boundaries, locks, recovery and limits](docs/fraud-review-decisions.md).
Changes remain uncommitted and unstaged.

## Completed foundation — Phase 8.1 / 8.2

Work is on `feature/fraud-review-audit`. The [review/audit architecture](docs/fraud-review-architecture.md)
adds forward-only V9, one assessment-correlated review per payment, independent
PENDING/APPROVED/REJECTED metadata and append-only canonical audits. Automatic creation
joins accepted REVIEW_REQUIRED processing; migration backfills only evidence-backed
pending metadata, never historical decisions. Entities/enums, narrow repositories and a
MANDATORY transaction-joining audit persistence service preserve package-by-layer design.

No approval/rejection business commands, financial release, REST or frontend review
functionality is implemented. V1–V8, ML evidence, payment idempotency, ledger guards,
funding and default-disabled asynchronous admission are preserved. **Fresh verification (2026-12-21): 29 targeted tests and the full backend suite of
561 tests in 44 classes passed, zero failures/errors/skips.** The late-binding ordering
regression was reproduced and fixed with commit-time automatic creation. Legacy/v2
backfill, unsafe-history refusal, rollback, concurrent duplicate/final metadata writes
and append-only guards passed. Existing JVM agent warnings were retained; frontend,
Python and browser checks were not repeated because those layers/contracts are unchanged.
Applied V1–V8 checksums, model/notebook files and default flags are preserved. Changes
remain uncommitted and unstaged.
The baseline below predates the separately finalized Phase 7 documentation; it is retained
as historical evidence rather than merged/rewritten by this narrowly scoped milestone.

## Historical baseline checkpoint

As of **2026-12-18**, Phases 1–6 are implemented within their agreed educational scope. `main` at **410eceb** includes the frontend implementation (PR #1) and finalization documentation (PR #2); the verified documentation baseline was committed as **410eceb**. **Phase 6 (6.1–6.8) is complete** on `feature/event-driven-payments`: Kafka transport, guarded async acceptance, validated result consumption/deduplication, bounded recovery, audited redrive, observability and end-to-end integrity evidence. See [completion report](docs/phase-6-completion.md). Default synchronous behavior remains unchanged; asynchronous admission stays disabled. Phase 7 real scorer/risk-service work and live cutover remain separate later approvals. Inspect branch and working tree before later work.

The baseline below was checked against current source, dependency manifests/lockfile, migrations, controllers, test definitions and existing reports. Historical full-stack results are distinguished from checks rerun during this review. See [AGENTS.md](AGENTS.md), [root setup](README.md), [the frontend guide](frontend/README.md) and [the Phase 5 completion report](frontend/docs/phase-5-completion.md).

The current `feature/ml-fraud-detection` work adds the reusable offline training pipeline
(see [ML execution guide](ml/README.md)) and the [internal inference foundation](ai-service/README.md).
At this historical checkpoint Phase 7 was in progress. The inference foundation loads an explicitly pinned,
trusted calibrated Random Forest once at startup and exposes health/readiness only.
Opt-in Python Kafka integration is now implemented in 7.9.2 (below), with no public
prediction API; Python transport defaults off and asynchronous admission remains disabled. Prior inference-foundation validation (before 7.9.1): **99 pytest tests passed without warnings**;
a disposable localhost HTTP smoke test loaded the existing verified model, returned 200
for health/readiness and 404 for prediction/docs, and exercised internal low-risk/review
outcomes. Existing notebooks/model artifacts were verified unchanged. Backend/frontend
regression suites were not rerun for this isolated Python addition.

## Milestone 7.9.1 — Kafka event contracts and backend balance snapshots

Historical checkpoint on `feature/ml-fraud-detection`; Phase 7 was still in progress at that milestone. See the
[final JSON contracts and migration guide](docs/payment-fraud-event-contracts.md).

- Forward-only V8 adds immutable sender/recipient acceptance balance snapshots and a
  request schema version to assessments, plus the echoed result threshold. It captures
  both balances under shared account locks in PostgreSQL UUID order inside the existing
  acceptance transaction. Payment/workflow/assessment/request outbox commit atomically.
- New `PaymentRequested.v2` and `FraudAssessmentCompleted.v2` contracts retain existing
  topic names and payment keys. Exact monetary strings, request/assessment correlation,
  model identity and probability/threshold strings are validated in Java and Pydantic.
  Shared JSON fixtures exercise both implementations. At the six-decimal wire boundary,
  probability encoding rounds conservatively upward; threshold equality requires review.
- Existing v1 event UUIDs, bytes, payloads and transport history remain unchanged.
  Missing balances remain NULL, never defaulted/backfilled. Python explicitly rejects
  v1/unknown versions; Java retains historical parsing/transport but blocks new automatic
  posting from snapshot-less legacy requests. Legacy reassessment remains future work.
- Confirmed gaps fixed: prediction outside the trained `amount <= sender_balance`
  domain could previously receive LOW_RISK; the backend permitted threshold equality.
  Predictor, consumer and DB gates now prevent those approvals. Request validation also
  rejects trailing JSON. V1–V7, public HTTP contracts, funding, Docker and default
  admission/consumer/publisher settings are unchanged. No policy/verdict is seeded.
- **Final fresh verification:** Java 21 full `./mvnw clean test` (offline with a task-local
  Maven cache) passed **532 tests in 42 classes**, zero failures/errors/skips. Earlier
  targeted contract/upgrade/PostgreSQL/Kafka execution passed 125 tests before final
  coverage additions. Python 3.12 `python -m pytest -q` from `ai-service/` passed
  **187 tests**, without warnings. V7→V8 preserves historical request IDs/bytes; tests
  cover exact/max snapshots, stable replay after balance changes, concurrent funding
  exclusion, atomic rollback, schema/threshold conflicts, eligibility and existing
  HTTP/Kafka/ledger reconciliation. Notebooks/model artifacts were verified unchanged.
- Documentation formatting, local links, embedded JSON/shared fixture equality, source
  scope, secret/path patterns and Git diff checks passed. Frontend/browser and ML training
  suites were not rerun: their source/artifacts and public APIs were unchanged.

Asynchronous admission remains disabled. No Python Kafka consumer/producer, durable
risk-service result store, reassessment generation advancement, review release or live
cutover is implemented. V8 requires a coordinated migration/deployment window with v2-aware
backend validators; it does not authorize an old node to publish or consume v2. All
changes remain uncommitted and unstaged; no commit/push/merge is part of this milestone.

## Milestone 7.9.2 — Python Kafka consumer and producer integration

Historical checkpoint on `feature/ml-fraud-detection`; Phase 7 was still in progress at that milestone. See
[operating/setup details](docs/python-kafka-integration.md).

- Added `app/kafka/consumer.py`, `producer.py`, `processor.py`, bounded configuration and
  sanitized failure codes under `ai-service/`. Pinned confluent-kafka **2.16.1**, tested
  with bundled librdkafka **2.16.0** against disposable Kafka **4.4.0**. Docker SDK **7.2.0**
  is a development-only test dependency; no runtime MLflow dependency was introduced.
- Reused the existing strict v2 schemas, trusted startup loader and calibrated predictor.
  The processor validates routing/key, model digest/version, threshold, snapshots, domain
  and deadline; it preserves all request/assessment correlation. It serializes conservative
  six-decimal scores and escalates threshold equality to REVIEW_REQUIRED.
- Deterministic UUIDv5 result identity and canonical JSON use the original request's logical
  snapshot timestamp anchor, not processing time. Identical replay under the same pinned
  model/runtime produces identical bytes, including after a new model/worker instance.
- The single-threaded worker has auto commit/store disabled. It commits only this request's
  explicit next offset, synchronously, after a positive producer delivery callback. Producer
  idempotence, acks=all, positive delivery reports and one in-flight request are enforced.
  Failure stops the worker unready without polling/committing past the failed input. No
  fallback approval, transient ERROR verdict, offset reset, DLQ or application retry loop
  is supplied. Comprehensive durable recovery/result persistence remains 7.9.3 scope.
- Integrated opt-in FastAPI startup, cached Kafka/assignment readiness, bounded shutdown
  and cleanup. Confirmed/fixed readiness blocking behind the inference lock; readiness
  now reads a thread-safe availability event. Confirmed/fixed partial thread-start cleanup;
  regression tests cover interrupted processing, commit responses and shutdown timeout.
- **Final fresh verification:** Python 3.12 combined `python -m pytest -q -m 'integration or
not integration'` passed **252 tests** (**245 unit + 7 real Kafka**), zero failures/errors/
  skips or warnings. The ordinary `python -m pytest -q` command intentionally excludes
  the explicit integration marker; missing Docker is an error when integration is selected.
  Real cases cover LOW_RISK/review, redelivery after confirmed output plus injected commit
  failure, duplicate request offsets, an invalid earlier record, real size-limit publication
  rejection/manual same-group recovery, broker pause, readiness and graceful lifecycle.
- A separate disposable Kafka smoke loaded the unchanged SHA-pinned verified **1.0.0**
  artifact: LOW_RISK **0.000000**, REVIEW_REQUIRED **0.982652** (upward wire rounding), both
  outputs delivered and request offset **2** confirmed. No MLflow imports or retraining.
  Tiny synthetic fixture models remain test-only; verified notebooks/artifacts are unchanged.
- Dependency pins, documentation links/format, source scope, secret/path patterns and Git
  diff were reviewed. No Java/backend, migrations, Compose, frontend or ML training source
  changed. Backend/frontend/browser/ML training suites were not rerun; the **532 backend**
  result remains historical 7.9.1 evidence, not a fresh claim for this milestone.

Python transport defaults off; Java asynchronous admission remains disabled. No policy,
verdict seed, financial database access or live cutover was introduced. Durable risk jobs/
results, replay beyond deadline expiry, corruption handling, broader rebalance/process-kill/
HA qualification, DLQ, authenticated-cluster testing and operational recovery remain future
work. Native inference has a soft processing budget; it cannot be forcibly interrupted,
but interrupted/late work cannot commit. Changes remain uncommitted and unstaged.

## Milestone 7.9.3 — Kafka failure recovery and durable idempotency

Historical checkpoint on `feature/ml-fraud-detection`; Phase 7 was still in progress at that milestone. See
[risk recovery, schema, setup and operating controls](docs/risk-failure-recovery.md).

- Added a mandatory, separate risk PostgreSQL database for enabled Python transport,
  distinct application/management credentials, pinned psycopg[binary] **3.3.4**, explicit
  checksummed forward-only migrations and an application-role/schema/financial-table
  boundary. Runtime credentials cannot migrate or reset immutable history/budgets.
  Kafka-disabled model health remains independent of database availability.
- Durable hash-only input identity bindings include malformed first-seen events. Valid
  requests retain original v2 bytes/correlation/deadline. Evaluation attempts and leases
  commit before inference; first assessment bytes/hash and outbox intent commit atomically
  before Kafka publication. Concurrent copies wait; committed results are never rescored,
  including under a different trusted model version/digest or after deadline expiry.
- Added durable publication attempts, exponential full-jitter backoff, fenced leases,
  exact-byte recovery and first-confirmed-delivery markers. Transient infrastructure
  retries are bounded and do not multiply storage retry budgets. Permanent/exhausted
  publication stays in HOLD; it never replaces an existing assessment with a dead letter.
- Safe deterministic `FraudRequestDeadLettered.v1` diagnostics use the existing request
  DLQ. They contain only fixed reasons, safe IDs/hashes and broker pointers, not raw invalid
  data/headers/errors. Canonical dead letters create no assessment. Conflicting copies
  cannot change the legitimate first result; they explicitly indicate that an assessment
  may already exist. Only confirmed assessment/DLQ delivery can acknowledge an input.
  A DLQ disposition halts the worker unready after its current safe commit; no later input
  is processed. Background DLQ recovery can halt before input acknowledgement and keeps
  that original record recoverable on restart.
- Added management-only idempotent audited retry grants and fresh/no-verdict evaluation
  resumption. Attempt counters, original bytes/IDs and deadlines never reset. Existing
  verdicts (including REVIEW_REQUIRED), expired/ineligible snapshots and backend holds
  cannot be overridden. No financial database access, new payment intent, policy seed,
  reassessment generation advancement or high-risk release is implemented.
- Consumer auto commit/store remain disabled. Committed offsets outside current log
  watermarks fail closed rather than silently resetting past retention/truncation gaps;
  only genuinely unset group cursors explicitly start at retained low watermarks.
  Readiness, structured safe logs and shutdown integrate storage/retry state.
- **Final fresh verification:** Python 3.12 combined `python -m pytest -q -m 'integration or not integration'`
  passed **322 tests: 292 unit and 30 real Kafka/PostgreSQL integration**, zero failures,
  errors, skips or warnings. Kafka **4.4.0** and PostgreSQL **17** cases cover crashes during
  evaluation and after persistence/broker acknowledgement, concurrent first-result and
  publisher fencing, genuine changed-model replay, conflicts (including malformed first
  inputs), database/broker outages, confirmation loss before/after commit, exact-offset
  ordering, durable exhaustion, migration checksum/forward upgrade and audited/refused
  interventions. All containers, ports and credentials are disposable/test-owned.
- Confirmed gaps fixed during review: malformed first-seen identities could otherwise be
  reused with changed payloads; a database success could briefly restore readiness during
  a known publication retry; nested retries could multiply budgets; implicit earliest-offset
  fallback could skip an existing out-of-range cursor. Regression tests cover each.
- Full backend/frontend/browser/training suites were not rerun: their source/configuration,
  applied backend migrations and model/notebook artifacts are unchanged. The **532 backend**
  and 7.9.2 verified-model smoke results remain explicitly prior evidence, not fresh 7.9.3
  claims. Source scope, dependency pins, documentation, secrets/path patterns and Git diff
  were reviewed. No retraining or development database/broker access occurred.

Asynchronous payment admission and Python transport defaults remain disabled. Durable
recovery is at-least-once and assumes retained risk data and Kafka durability. Native/DB
calls have soft budgets and bounded shutdown waiting, not forcible cancellation. Disk-loss,
cluster restore/HA qualification, authenticated/TLS cluster tests, archive/alerting/operator
UI and new backend assessment generations/review release remain outside this milestone.
Some malformed/expired/ineligible DLQs require authorized upstream correction/reassessment,
not an unsafe rewrite of the original request.

## Phase 7 — Fraud service Docker containerization

Implemented on `feature/ml-fraud-detection`, verified **2026-12-21**. Phase 7 remains in
progress and live asynchronous admission is not approved. See the [container operating
guide](docs/fraud-container-operations.md).

- Added a two-stage Python 3.12.12 slim Bookworm image pinned by SHA-256 manifest digest,
  wheel-only runtime installation, UID/GID 10001, health probe and exec-based startup.
  The build context allowlist excludes secrets, model files, notebooks, tests and MLflow.
- Added opt-in Compose `fraud-service`, `risk-postgres` and one-shot `fraud-migrate`.
  The new risk volume and internal network are separate; no new host ports are exposed.
  Existing PostgreSQL/Kafka service definitions and volume definitions were compared
  programmatically to HEAD and remain identical. Existing topic provisioning stays in
  Spring Kafka; the isolated harness creates matching disposable fixtures only.
- External file secrets separate admin, migrator and runtime roles. First-volume SQL
  bootstrap safely quotes passwords; migrations run with the unprivileged schema owner,
  never the app role. The runtime receives no management secrets and waits for successful
  checksum-verified migration and healthy Kafka. Risk DB health checks use the final TCP
  server rather than the temporary initialization socket server.
- Explicit model and metadata files are individually read-only mounted with independent
  required integrity pins. Startup feature/class/version/threshold verification remains
  unchanged. Read-only root, bounded tmpfs, dropped capabilities, no-new-privileges,
  init/SIGTERM forwarding and a 60-second stop grace period harden the runtime.
- **Fresh verification:** the full Python suite passed **328 tests (298 unit and 30 real
  Kafka/PostgreSQL integration)** with zero failures, errors, skips or warnings. The six
  new secret-entrypoint tests were also rerun after isolating inherited credential variables.
  The real-image Compose harness passed on **Linux ARM64**, using a disposable broker,
  risk DB/volume and the existing reviewed model. It verified readiness, UID/secret/mount
  isolation, real inference (`LOW_RISK`, probability `0.235750`), payment correlation,
  confirmed offsets, database/container recreation, idempotent migration, duplicate
  replay without re-scoring, pre-publication process crash recovery, graceful shutdown
  and HTTP 503 for an invalid artifact digest. Two unique persisted assessments and
  source offset **3** remained after replay/recovery, with original result hashes retained.
- Confirmed setup issues corrected: YAML flow syntax split an unquoted tmpfs option;
  mounted shell bootstrap execution was not portable in the local environment. Quoted
  tmpfs options and a psql SQL bootstrap pass the real-image harness. The shutdown
  assertion recognizes Uvicorn's completed graceful SIGTERM exit (0/143), rejecting
  forced termination. The negative probe waits for HTTP startup and passes source text
  directly, avoiding nested command quoting errors.
- Backend/frontend/browser/training suites were not rerun: their code and backend
  migrations are unchanged. Existing notebooks/model artifacts were hash-verified
  unchanged; no retraining, development data access or existing process interruption.
  Documentation links/formatting, default Compose opt-out, source scope and Git diff
  checks passed. All changes remain uncommitted and unstaged.

This is local container infrastructure, not an HA/TLS/security-scanned production release.
Image scanning/signing, full dependency hash locking, remote authenticated/TLS cluster
qualification, secret rotation automation, backup/restore drills and resource/load sizing
remain future work. MLflow stays offline; Java admission and database cutover stay off.

## Phase 7 — End-to-end integration and controlled activation

Verified **2026-12-21** on `feature/ml-fraud-detection`. The new disposable lifecycle
harness uses real Spring HTTP, PostgreSQL, Kafka and the containerized verified model;
only its private process/database enable asynchronous admission. It reuses existing
topic provisioning and financial integrity assertions. Runtime source, public API
contracts, migrations and all default activation settings are unchanged. No Phase 8
manual-review release was introduced and no confirmed application defect required a fix.

- Real low risk completes; genuine high risk remains review-PENDING without posting.
  HTTP/request/result duplicates retain one financial posting; conflicting key reuse
  returns 409. Two concurrent 60 EUR requests with the same 100 EUR snapshots produce
  one completion and one durable insufficient-funds rejection after fresh locking checks.
- Invalid results quarantine without approving, broker/scorer outages recover durably,
  and turning a node flag off cannot bypass the one-way DB gate. Pending replay stays
  PENDING, new mismatched admission returns 503 and DB reversal fails. Existing direct
  SQL/synchronous/recovery bypass regressions also passed.
- **Real-model financial evidence:** 56 payments (44 completed, 6 rejected, 6 review-PENDING),
  21 transfers matched 21 durable risk assessments, 44 balanced journals, 88 entries,
  71 published outbox events and **zero mismatches across 18 checks**. Pending reviews
  have no journals and all risk outputs are DELIVERED.
- **Fresh suites:** backend **532** (42 classes); frontend unit/component **312**;
  existing real-HTTP **5** and Playwright **57**; new async Playwright **15**; fraud Python
  **328** (30 real Kafka/PostgreSQL integration); offline ML **26**. No failures/errors/skips.
  MLflow emitted three unsuppressed dependency deprecation warnings; Node browser color
  notices were retained. Frontend lint/typecheck/format/build results are recorded in the
  [integration review](docs/phase-7-integration-review.md).
- Async browser tests cover genuine PENDING→COMPLETED, review-PENDING and posting rejection,
  double-submit protection, original-intent retry, status checks, payment details, logout,
  axe checks and responsive overflow in Chromium/Firefox/WebKit plus touch phone/tablet.
- All resources/data are disposable; development processes and verified model/notebook
  hashes are preserved. Controlled activation and **pause-only rollback** instructions
  document retained gates/keys/offsets and explicitly exclude live cutover authorization.

At this historical Phase 7 checkpoint, high-risk release,
production model/security approval, AMD64/HA/TLS/multi-node/DR/load qualification and
manual screen-reader/physical-device checks remain future work. See the [full evidence
and operating procedure](docs/phase-7-integration-review.md). Changes remain uncommitted
and unstaged.

## Roadmap

| Phase | Scope                                  | Status                                                                      |
| ----- | -------------------------------------- | --------------------------------------------------------------------------- |
| 1     | Project foundation and environment     | Complete                                                                    |
| 2     | Authentication and authorization       | Complete                                                                    |
| 3     | Bank accounts and balances             | Complete                                                                    |
| 4     | Payment engine and double-entry ledger | Complete                                                                    |
| 5     | Frontend development                   | Complete within documented educational scope                                |
| 6     | Kafka and event-driven backend         | Complete; opt-in transport and guarded admission                            |
| 7     | ML fraud detection                     | Complete within documented model/inference/transport scope; no live cutover |
| 8     | Fraud review and audit management      | Complete: milestones 8.1–8.8; see completion report                         |
| 9     | Security hardening and DevOps          | **Complete: 9.1–9.7; CI and GHCR verified**                               |
| 10    | Deployment and project finalization    | In progress: app and fraud flow deployed; portfolio work remains           |

Eight of ten phases are complete (phase count, not effort estimate). Completion does not
authorize live activation, policy seeding, fake approvals or production deployment.

## Verified architecture and dependencies

- Implemented code lives in backend/, frontend/ and ml/; ai-service/ provides internal Python inference with FastAPI health/readiness, independently pinned artifact verification and fail-closed prediction. Offline training uses MLflow; runtime inference does not. infrastructure/ now holds container verification/examples, and .github/workflows/ implements gated component CI/image publication. Root tests/ remains unused scaffolding; the public demo deploys only the core app (see docs/rahti-deployment.md). Root docs/ contains event-driven architecture and operating guides. The backend event/ layer contains delivery snapshots, strict request/terminal/result validation and Kafka adapters; it connects to the opt-in Python scorer in disposable verified environments; live activation remains disabled.
- Backend: Java 21 target, Spring Boot 4.2.0, Maven wrapper distribution 3.10.3, Spring Security/JWT, Spring Data JPA, Flyway and PostgreSQL 17. Compose supplies PostgreSQL and a pinned Kafka 4.4.0 KRaft broker. Spring Boot manages Spring Kafka 4.2.0/Kafka clients 4.4.0; Testcontainers is 2.0.5. See [Kafka setup](docs/kafka-local-setup.md). Existing packages are controller, service, repository, entity, dto/request, dto/response, mapper, security, config, exception and enums, plus the event transport layer. Continue package-by-layer and manual DTO mappers.
- Resolved frontend baseline: React 19.3.1, TypeScript 6.0.3, Vite 8.4.4, MUI/Icons 9.6.0, React Router 7.18.7, Axios 1.22.0, TanStack Query 5.108.7, React Hook Form 7.93.0, Zod 4.6.7 and lossless-json 4.3.4. Preferred Node is 24.21.0. Test tools include Vitest 5.1.2, React Testing Library 16.3.3, Playwright 1.66.0 and axe 4.14.1. Manifests/lockfile remain authoritative when versions change.
- Flyway V1 creates users, V2 creates bank_accounts, and V3 creates payments, ledger_accounts, ledger_journals, ledger_entries and outbox_events, with zero-balance ledger backfill. V4 adds stream sequencing, frozen terminal envelopes/bytes/hashes, fenced relay state and a sanitized diagnostic outbox. V5 adds fraud policies, workflows, assessments, typed request links and a guarded one-way DB cutover control. It does not activate async mode or seed any default approval. V6 adds a transactional inbox, immutable first-result bindings, durable retry tasks and Kafka-origin sanitized diagnostics. V7 adds immutable redrive audit and fenced replay metadata without changing event content or first-ack history. V8 adds immutable balance snapshots and v2 threshold/domain gates. V9 adds canonical fraud reviews/audits with safe pending-only backfill. V10 adds audit-linked durable execution intents and human authority gates without rewriting ML evidence. Applied V1–V10 are immutable; future changes use forward migrations.

## Completed baseline

- Phase 1: monorepo, Java backend, PostgreSQL 17 Docker Compose, Flyway, health endpoint and environment configuration.
- Phase 2: registration/login, BCrypt, JWT, CUSTOMER/ADMIN roles, current-user eligibility checks and isolated PostgreSQL integration tests. JWT signing configuration requires exactly 32 decoded Base64 bytes. Login intentionally returns an access token; refresh/session APIs are added in Phase 9.2; public administrator provisioning remains absent.
- Phase 3: account creation/list/details, owner isolation, 20-digit internal account numbers, EUR balances, optimistic locking and bounded account-number collision recovery. Account numbers are strings; API account IDs are UUIDs.
- Phase 4: simulated funding, internal transfers, actor/type/key-scoped idempotency, canonical fingerprints, transactional ledger posting, terminal-state immutability, outbox persistence and ownership-scoped payment/transaction history. Individual monetary values are limited to 99,999,999,999,999,999.99 EUR with exact cents, no overdrafts and no rounding.
- Phase 5: initialization; design/layout/routing; authentication; dashboard/accounts; transfers; payment/transaction history; administrator funding; responsiveness/accessibility/performance; full-stack browser tests; documentation. JWTs remain memory-only; owner-scoped query caches are cleared on logout/expiry while original-actor financial intent recovery remains isolated in memory. Persisted sessionStorage markers contain no payload/key/token.

### Current transaction and outbox behavior

Default synchronous acceptance commits a durable PENDING intent independently of posting,
without a request event. Explicit async acceptance commits payment/workflow/assessment/v2
request outbox atomically. Low-risk consumption joins inbox and posting; high risk creates a
pending review and canonical audit atomically, retaining original REVIEW_REQUIRED evidence.
Human approval commits review/audit/execution intent before shared-engine posting; rejection
commits decision/audit/payment/workflow/terminal outbox without a journal. Approved execution
rechecks current eligibility, ownership, policy/deadline, account status, funds and overflow.
Completed posting atomically updates balances, one balanced journal/two entries, payment,
workflow, execution and terminal outbox. Claim leases/counters/dispositions are fenced and
bounded; HELD/expired/metadata-only work cannot bypass the database gate through replay.

The opt-in relay publishes typed requests and terminal facts with stable IDs, immutable bytes,
per-payment sequences and acknowledgement/retry/quarantine. Both LOW_RISK authority and
canonical human-review authority preserve original assessment/inbox evidence. Terminal
review rejections use the existing safe code FRAUD_REVIEW_REJECTED. Python persists its
first result before publishing; database effects/deduplication precede Kafka acknowledgement.
Transport is at least once. See [Phase 8 completion](docs/phase-8-completion.md) and
[decision/recovery details](docs/fraud-review-decisions.md).

Public financial statuses remain PENDING/COMPLETED/REJECTED. Independent human review
states and technical execution states are not financial completion. Customer DTOs add safe
PROCESSING/UNDER_REVIEW/COMPLETED/UNSUCCESSFUL lifecycle projection after ownership checks.
Funding remains synchronous; async admission defaults off and requires separate live approval.

### Validation evidence

Current totals are the 8.7 **1,522 tests / 26 zero-discrepancy checks** above; the following
Phase 5 measurements are historical and are not newly rerun finalization results.

The [Phase 5 completion report](frontend/docs/phase-5-completion.md) records verification on 2026-12-17: **298 backend tests, 312 frontend tests, 5 real-HTTP integration tests and 57 browser checks**, totaling **672 checks**, including browser-project repetitions rather than 672 distinct journeys. It records passing lint, typecheck, formatting, build and documentation-link checks.

The reported disposable full-stack database contained **143 payments, 130 balanced journals, 260 entries and 142 outbox events**, with zero balance, payment-state or event reconciliation mismatches. These are fixture results, not current development data or platform statistics.

Final recorded entry bundle: **576.688 → 489.473 kB** (approximately 15.12% smaller), rather than the earlier 489.44 kB intermediate result. Vite reports approximately 155.20 kB gzip for the final entry. The existing local bundle manifest/report confirms 489,473 entry bytes; this review did not regenerate the pre-optimization baseline or claim new performance improvements. The cold sign-in graph shrank; the authenticated dashboard graph grew slightly, as documented.

The browser suite defines five shared projects (Chromium, Firefox, WebKit desktop; Chromium touch phone; WebKit touch tablet), with eleven shared scenarios each, plus a Chromium native-check project for actual 200%/400% tab zoom and real server JWT expiry: 57 checks. Rendered axe includes contrast. Physical-device, screen-reader and other documented manual checks remain incomplete; no WCAG certification or production-readiness claim is made.

**Checks from the earlier root-document verification (2026-12-17), not a new 6.1 runtime test run:** `./mvnw test` in backend passed **298 tests**, with zero failures/errors/skips; `npm test` in frontend passed **312 tests** across 22 files. Root Markdown formatting, local documentation targets and the final documentation-only diff were checked. The separate 5-test frontend real-HTTP suite, 57-check Playwright matrix, production build and 143-payment full-stack reconciliation remain last recorded Phase 5 results, not fresh runs in this documentation-only task.

### Existing API surface

Verified against controllers, DTOs and security configuration:

| Method     | Path                                                                                    | Access / contract                                                   |
| ---------- | --------------------------------------------------------------------------------------- | ------------------------------------------------------------------- |
| POST       | `/api/auth/register`                                                                    | Public; creates CUSTOMER and returns safe user DTO, without a token |
| POST       | `/api/auth/login`                                                                       | Public; returns accessToken, tokenType, expiresIn and safe user DTO |
| GET        | `/api/users/me`                                                                         | Authenticated eligible user                                         |
| POST / GET | `/api/accounts`                                                                         | Active CUSTOMER; bodyless creation / owned unpaginated list         |
| GET        | `/api/accounts/{id}`                                                                    | Owned account                                                       |
| GET        | `/api/accounts/{id}/transactions`                                                       | Owned, paginated completed ledger postings                          |
| POST       | `/api/payments/transfers`                                                               | Active CUSTOMER owning source; Idempotency-Key required             |
| GET        | `/api/payments` and `/api/payments/{id}`                                                | CUSTOMER ownership-scoped lifecycle history/details                 |
| GET        | `/api/admin/status`                                                                     | Active ADMIN access check, not platform statistics                  |
| POST       | `/api/admin/payments/funding`                                                           | Active ADMIN; simulated funding with Idempotency-Key                |
| GET        | `/api/admin/payments/{id}`                                                              | Active ADMIN; known payment inspection                              |
| GET        | `/api/admin/fraud-reviews` and `/api/admin/fraud-reviews/{id}`                          | Current ACTIVE/ADMIN; queue/investigation                           |
| POST       | `/api/admin/fraud-reviews/{id}/approve` and `/api/admin/fraud-reviews/{id}/reject`      | Current ACTIVE/ADMIN; justification-only immutable decision         |
| GET        | `/api/admin/audit-logs`                                                                 | Current ACTIVE/ADMIN; paginated canonical review audits             |
| GET        | `/actuator/health`                                                                      | Public status only                                                  |
| GET        | `/actuator/health/**`, `/actuator/info`, `/actuator/metrics/**`, `/actuator/prometheus` | Current active ADMIN; see operating guide                           |

Actor identity comes only from the JWT, with current database eligibility/role checks. Missing/non-owned customer resources return the same 404. Financial POSTs require exactly one nonblank key of at most 128 Java string characters: new payment 201, replay 200, with Location/Idempotent-Replay metadata; a new business REJECTED payment also returns 201. Conflicting request reuse returns 409. Infrastructure 503 may include the accepted payment Location for recovery. See [the full payment contract](backend/docs/payment-api.md).

Payment/transaction pages default to 20, cap at 100 and order by createdAt then UUID descending. Payment history includes lifecycle outcomes; transaction history contains only committed financial postings. The five review/audit endpoints are implemented; see [their separate contract](docs/fraud-review-api.md). Review decisions use intrinsic tuple idempotency, not financial Idempotency-Key headers. Counterparty/account lookup and account-status modification remain absent. Phase 9.2 adds CSRF/refresh/logout endpoints documented in the session contract.

## Phase 6 — milestones and approval boundaries

- [x] 6.1 Architecture and event contract design: inspect existing outbox schema, define event types, versioning, keys, ordering, retry/DLQ policy, consumer deduplication and migration strategy. **Design delivered:** [docs/event-driven-architecture.md](docs/event-driven-architecture.md); used for authorized 6.2 foundation work, with later execution/cutover gates preserved.
- [x] 6.2 Local Kafka infrastructure and Spring configuration: pinned Kafka 4.4.0 KRaft, persistent volume, health check, host/container listeners; Boot-managed Kafka dependencies, opt-in topic provisioning, safe client defaults, validated topic settings and isolated tests. Payment services/API/migrations unchanged. See [setup and validation](docs/kafka-local-setup.md).
- [x] 6.3 Reliable transactional outbox publisher: V4 metadata/backfill, immutable terminal envelopes, independent sequencing, bounded per-stream claims, renewable fencing, Kafka acknowledgement, exponential jitter/circuit breaker and durable failure/quarantine tracking. Async execution stays disabled. See [outbox guide](docs/outbox-publisher.md) for tests and operating limits.
- [x] 6.4 Payment-request event and asynchronous lifecycle preparation: V5 policy/workflow/assessment persistence and database fraud gate; atomic async acceptance, stable request publication, status-only replay and fresh gated posting/recovery. Application flag and DB mode default synchronous/off, no automatic approval/cutover/fallback. See [foundation guide](docs/asynchronous-transfer-foundation.md).
- [x] 6.5 Fraud-result consumer foundation: strict v1 validation/correlation, V6 transactional inbox/first-decision binding, MANDATORY joining posting, durable deduplication/quarantine and bounded deferred recovery. High risk routes to REVIEW_REQUIRED; receipt/effect commit precedes offset acknowledgement. Flags/admission remain off; only test fixtures supply results. See [consumer guide](docs/fraud-result-consumer.md).
- [x] 6.6 Failure handling and observability: bounded-label Micrometer/Prometheus instrumentation, protected management endpoints, cached Kafka health, sanitized pipeline logs and V7 audited exact-identity redrive using existing relay/consumer paths. Async admission remains disabled. See [operating guide](docs/event-pipeline-operations.md).
- [x] 6.7 Integration and financial integrity tests: 15 real HTTP/PostgreSQL/Kafka journeys using a test-only request-driven assessor; disposable database cutover, publication/result consumption, duplicate/replay, broker pause/quarantine recovery, rollback/redelivery, concurrent spending, expiry and posting-time funds checks. Fifteen independent SQL reconciliation checks run after each scenario. See [financial integrity review](backend/docs/event-driven-financial-integrity-review.md).
- [x] 6.8 Documentation and phase review: aligned current architecture/operating guides, completion report, reused verified 6.7 evidence, preserved defaults and Phase 7 scope; documentation-only consistency/link/format checks. No runtime edits or regression rerun. Git operations separate.

Completed Phase 6 scope does not authorize later phases or live activation. Agree on the asynchronous cutover before changing transfer semantics. Existing terminal outbox events and future request events must coexist safely with current uniqueness, immutability and payment/journal constraints; new state/schema changes require reviewed forward migrations. Topic/schema contracts and future database/application changes are described in 6.1. Milestone 6.2 selects/tests the broker/client foundation only; request schemas and fraud-gated acceptance/posting foundations are implemented in 6.4; opt-in result consumption is implemented in 6.5; the real scorer and live cutover remain unimplemented/disabled. The relay validates/publishes requests and terminal outcomes with explicit routing. Kafka provisioning defaults to disabled; enabling it does not change payments. Preserve synchronous execution until an approved cutover explicitly replaces it; never run two independent posting paths.

**6.1 design verification:** current source/contracts/constraints and primary Kafka/Spring/PostgreSQL references were reviewed. Markdown, local links and embedded JSON examples were checked. No runtime tests, Kafka resources, migrations or application changes are claimed for this design-only milestone.

**6.2 verification (2026-12-17):** targeted Kafka/configuration tests passed **8/8**;
full `./mvnw test` passed **306 tests**, zero failures/errors/skips. Managed dependencies
resolved Spring Kafka 4.2.0 / Kafka clients 4.4.0 / Testcontainers 2.0.5. A disposable Compose
project verified Kafka 4.4.0 healthy startup, host and container listeners and persistence
across broker recreation; only its own resources were removed. Example Compose validation,
Markdown formatting, local links and diff checks passed. No migrations, payment behavior,
API contracts or frontend changed; frontend/browser suites were not rerun. No publishers,
business listeners, runtime event schema processing or async transfer cutover are implemented.

**6.3 verification (2026-12-17):** final `./mvnw clean test` passed **360 tests**,
zero failures/errors/skips. This adds 54 outbox checks (19 configuration, 14 contract,
5 backoff and 16 Kafka/PostgreSQL integration cases). Coverage includes historical V3
upgrade, independent sequencing, real broker connection failure/recovery, concurrent
bounded claims, lease renewal/takeover, stream head blocking, quarantine/DLQ, rollback
and duplicate original bytes after broker ack/database tracking failure. Existing
financial/API regressions passed; V1/V2/V3 and payment services are unchanged. Publisher
and Kafka opt-ins default off, and financial integration tests force both off. No
request events, financial consumers or asynchronous execution are enabled. Setup/docs,
local links and diff checks passed; frontend/browser suites were not rerun. See
[operating guide and limitations](docs/outbox-publisher.md).

**6.4 verification (2026-12-17):** final `./mvnw clean test` passed **386 tests**,
zero failures/errors/skips. The 26 new checks comprise 23 PostgreSQL/Kafka/MockMvc async
cases and 3 configuration cases. They verify atomic acceptance/request rollback, duplicate
and conflicting keys, owner/session rules, exact 0.01/maximum request amounts, publication,
missing/high/error/wrong-model/revoked/expired assessments, commit-time expiry, direct SQL
bypass, consumed-approval rollback, concurrent approved spending, durable business rejection,
legacy pending conversion and historical completed payments. Default funding/transfer,
financial HTTP smoke and publisher regressions passed. V1–V4 are unchanged; V4 checksum
matches the 6.3 baseline. No dev database/cutover, consumer, scorer or fake approval was
introduced. Documentation format/link/diff checks passed; frontend/browser suites were not
rerun because default API behavior and frontend are unchanged. All work remains uncommitted.

**6.5 verification (2026-12-17):** final `./mvnw clean test` passed **451 tests**,
zero failures/errors/skips. The 65 additions are 37 real PostgreSQL/Kafka consumer cases,
17 strict parsing/contract cases and 11 startup/configuration cases. Coverage includes
real consumption/offset commits, rollback at effect and commit boundaries, redelivery
after lost offset acknowledgement, concurrent duplicate and conflicting results,
review/error/stale/correlation/eligibility behavior, safe DLQ, durable retry/exhaustion,
joining guards and opt-in startup with no broker. Review fixed recovery clearing an
existing hold, assessed joining of an ungated legacy intent, and broker/topic startup
coupling; regression cases now cover them. Existing funding/HTTP/API/ledger and publisher
suites passed. V1–V5 were preserved; consumer/admission flags stay false by default and no
policy/model/verdict is seeded. No dev data or live cutover was used. Frontend/browser
suites were not rerun because default HTTP behavior and frontend are unchanged. Docs,
local links and final diff checks passed.

**6.6 verification (2026-12-18):** final `./mvnw clean test` passed **495 tests**,
zero failures/errors/skips. The 44 additions comprise 14 PostgreSQL/Kafka redrive/metrics
cases, 19 PostgreSQL/MockMvc management security and broker-outage cases, one real Kafka
health case, and ten telemetry/failure/logging/health unit cases. Tests verify unchanged
bytes/IDs/first acknowledgements, audited same-request concurrency, rollback recovery,
current-admin authorization, immutable audit/receipts, existing hold/exhaustion refusal,
durable state metrics, sanitized failure messages, protected Prometheus export and
preserved DOWN/OUT_OF_SERVICE 503 mappings. Broker unavailability leaves root health and
synchronous funding available. Existing publisher recovery, financial HTTP, payment,
ledger and consumer regressions passed. V1–V6 checksums are unchanged; V7 applies in
isolated upgrade/fresh-schema tests. No development data or live cutover was used.
Documentation formatting/local links, changed-file secret-pattern scan and diff checks
passed. Frontend/browser suites were not rerun: no frontend/business API changes. Metrics
remain cached/process-local; no monitoring stack, real scorer, archive policy or operator
HTTP/CLI/UI was added. See [operating guide](docs/event-pipeline-operations.md).

**6.7 verification (2026-12-18):** final `./mvnw clean test` passed **510 tests**,
zero failures/errors/skips. The 15 new real TCP HTTP/PostgreSQL 17/Kafka 4.4.0 journeys
use a request-driven test-only assessor and a one-way cutover only in fresh disposable
schemas. They verify success/review, concurrent HTTP idempotency, exact-byte duplicate
results and request/terminal redrive, broker pause/recovery with synchronous funding/replay,
real broker size-limit quarantine/repair, late-effect rollback/durable retry, unacknowledged
inbox failure/redelivery, concurrent and opposite-direction transfers, real deadline expiry,
posting-time insufficient funds, source ownership/roles and fraud-gate bypass rejection.
Each scenario runs 15 independent SQL mismatch queries: all 225 checks passed. Across
isolated scenario end states: 35 payments, 30 journals, 60 entries, 50 business outbox
events, 19 inbox receipts and 3 redrive audits; zero mismatches. Review strengthened the
balanced direct-SQL test to require the specific consumed-assessment gate failure.
No runtime defect was confirmed; application source/dependencies, Docker configuration and
V1–V7 are unchanged. Existing financial HTTP, ledger, concurrency, consumer, migration and
security regressions passed. Format/local-link/credential-pattern/diff checks passed.
No development data or live cutover was used. Frontend/browser suites were not rerun;
real scorer/live activation, HA/disk-loss/process-kill qualification and production load
remain outside this backend milestone. See the [financial integrity review](backend/docs/event-driven-financial-integrity-review.md).

**6.8 finalization (2026-12-18):** documentation-only review aligns README, AGENTS, this
plan and the existing architecture/setup/recovery guides with the implemented pipeline.
[Phase 6 completion report](docs/phase-6-completion.md) covers migrations V4–V7, event
contracts, opt-in configuration, guarantees, prior evidence and limits. Verified 6.7
results are reused: **510 tests**, zero failures/errors/skips; 15 end-to-end scenarios,
225 successful SQL checks and zero reconciliation mismatches. Existing reports/log evidence
were inspected, not regenerated. No regression/frontend/browser suite was rerun. Markdown,
local targets/anchors and non-documentation preservation are checked for finalization.
Asynchronous admission remains off; Phase 7 dataset/model/Python/risk-owned persistence
scope is preserved. All changes remain uncommitted; existing 6.7 work is retained.

The agreed flow at the Phase 6 checkpoint was: PENDING plus request event atomically → Kafka → Python fraud assessment → backend validates/deduplicates the result → fresh eligibility/funds checks before low-risk posting; high-risk outcomes await authorized review. Python never writes balances or ledger entries, AI failure never silently approves and there are no initial fund holds. Phase 6 implemented acceptance, fraud gates and validated consumption behind disabled admission. Phases 7–8 subsequently implemented the real Python scorer and audited human release; live cutover remains unapproved.

## Later phases

- Phases 7 and 8 are complete within their documented educational/model/transport/review scope; live activation is not approved. See [Phase 7 evidence](docs/phase-7-integration-review.md) and [Phase 8 completion](docs/phase-8-completion.md).
- **Phase 9 — 9.1–9.7 complete:** security review, implemented session revocation/refresh, implemented rate limiting, secure admin provisioning and security-gated CI/CD; remaining operational hardening. Extend existing containers, metrics and recovery foundations; do not recreate or silently enable them.
- Phase 10: deployment feasibility (CSC Rahti resources/services require verification), deployment, smoke tests, diagrams, portfolio documentation and demonstration.

## Technical debt and limitations

The [classified security findings register](docs/security-architecture.md#3-existing-protections-and-confirmedunverified-findings)
is the Phase 9 source of priority/evidence status. Confirmed missing server termination
is distinct from current eligibility checks that already work. Missing application rate
limits do not prove a successful account attack/DoS; local plaintext and actual DB role
privileges need deployment qualification. No current CVE, XSS, SQL injection, SSRF, leaked
credential or broken owner check was newly demonstrated by this documentation review.

- High: durable uncertain-payment recovery across reloads/cross-tab use; concurrent registration error handling; login rate limiting; secure admin provisioning and production hardening. Backend current-user/role eligibility checks already exist; Phase 9.2 now adds DB session revocation and rotating refresh infrastructure.
- Registration detail: normalized email uniqueness is enforced by PostgreSQL. AuthService checks existsByEmail before save, but a concurrent losing insert can fall through the generic DataAccessException/TransactionException 503 handler rather than the dedicated duplicate-email 409. This is a source-based error-contract/test gap, not evidence that duplicate accounts bypass the constraint; no new concurrency reproduction was performed in this review.
- Logging detail: LoginRequest/RegisterRequest/AuthResponse are records with sensitive password/token fields and generated toString behavior. Treat raw DTO logging as a hardening risk. No production logger/System.out/console call exposing these DTOs was found; do not describe an observed credential leak without evidence.
- Other: device/session UI and retention cleanup, standardized filter-level security errors, account creation idempotency, UUID-only recipient addressing/no lookup API, account pagination/quotas, offset pagination consistency, DB lock timeouts and runtime/schema role separation, reconciliation/query scaling, manual pending recovery, physical-device and screen-reader testing. A conservative missing-recovery marker has no independent support-resolution UI; do not bypass it by inventing a replacement key.
- No real banking integration. The opt-in real Python scorer, durable risk store, validated result consumption and bounded deferred/review execution recovery are implemented and tested. Default admission remains off; the only approved live cutover is the public Rahti demo (27 December 2026), and no production-qualified deployment exists. Reassessment/generation advancement, general PENDING recovery, HELD intervention, adoption of metadata-only old decisions, dedicated review metrics, operator tooling, archival and replicated/restore/load qualification remain incomplete. Human review release/API/UI are implemented, not future scope. Authenticated wrappers retain REQUIRES_NEW; background execution joins the existing posting core without fabricated JWTs. No production-readiness or full WCAG compliance claim is made.

## Updating this plan

After each milestone, record verified completion, test results, important decisions and remaining limitations. Keep roadmap and implementation status consistent with source. Never mark an unverified milestone complete. Keep Git operations separate from implementation; explicit user instructions govern any commit, push, PR or merge.
