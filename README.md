# SecurePay

**Live demo: <https://securepay.samirbk.dev>** (simulated money only; use made-up details).
It runs the core payment app on CSC Rahti without the fraud flow: see
[deployment notes](docs/rahti-deployment.md).

SecurePay is an educational, simulated financial platform. **Phases 1–8 are complete
within their documented scope**, including ML fraud assessment and administrator fraud
review/audit management. **Phase 9 — Security Hardening and DevOps is complete (9.1–9.7)** ([report](docs/phase-9-completion.md)). It does not
process real funds or connect to a real bank. Asynchronous admission stays disabled by
default; completion is not approval for live activation. See [Phase 8 completion](docs/phase-8-completion.md).

## Implemented backend

Java 21, Spring Boot, Spring Security/JWT, Spring Data JPA, Flyway, and PostgreSQL
provide registration/login, CUSTOMER/ADMIN authorization, user profiles, EUR accounts,
simulated administrator funding, customer transfers, payment/transaction history,
fraud review decisions and canonical audit history.
The project retains its package-by-layer architecture: controllers, DTOs, mappers,
services, repositories, entities, and enums.

## Full-stack architecture and features

The React/TypeScript frontend provides registration/login, customer dashboards, account
creation/details, transfers, payment lifecycle history, completed transaction history,
and administrator access checks, simulated funding, payment inspection, fraud investigation,
approval/rejection and correlated audit history. Displayed financial data comes from the actual backend; platform statistics and account lookup
features unsupported by that backend are not fabricated.

```mermaid
flowchart LR
    Browser[React + TypeScript + Material UI] -->|HTTP /api| Proxy[Vite proxy in development]
    Proxy --> API[Spring Boot + JWT + services + JPA]
    API --> DB[PostgreSQL 17: ledger + reviews/audits + outbox/inbox]
    DB --> Relay[Opt-in fenced outbox relay]
    Relay -->|request / terminal / diagnostic| Kafka[Kafka: requests / results / terminal facts]
    Kafka -->|fraud results only| Consumer[Opt-in validated result consumer]
    Consumer --> DB
    Kafka -->|requests, opt-in| Risk[Python trusted model + separate risk PostgreSQL]
    Risk -->|durable assessments| Kafka
    API -->|audited review execution, same ledger engine| DB
```

TanStack Query manages owner-scoped reads; Axios attaches an in-memory JWT. Zod validates
contracts, and lossless JSON plus bigint cents preserve monetary precision. Client role
guards guide navigation; backend authentication, eligibility and ownership checks remain
the security boundary. Phase 6 implements typed request/terminal publication, validated
fraud-result consumption, transactional inbox/deduplication, durable recovery, metrics and
audited redrive. Default transfers and funding remain synchronous; asynchronous admission
is disabled. The trusted-model Python assessor and separate durable risk database are implemented
and tested in isolated infrastructure. High-risk review uses audited human execution authority,
not a rewritten model verdict. See [Phase 8 completion](docs/phase-8-completion.md) for
implemented guarantees, validation and the separate live-cutover boundary.

```text
backend/             Java package-by-layer implementation, migrations, tests and API docs
frontend/src/        React package-by-layer implementation and unit/component tests
frontend/e2e/        Playwright UI, accessibility, zoom and session tests
frontend/scripts/    Disposable full-stack runner and bundle measurement
frontend/docs/       Frontend completion, admin review UI and accessibility/testing guides
compose.yaml         Local PostgreSQL/Kafka plus opt-in fraud runtime and separate risk PostgreSQL
.env.example         Backend/Compose environment template, without working secrets
```

## Local development

Prerequisites: Java 21+ with Java 21 source compatibility, a running Docker-compatible
engine, Python 3 for integration runners, and Node/npm. The frontend pins Node 24.21.0
in `.nvmrc`; validation used npm 11.19.0. The Maven wrapper is included.

From the repository root, on first setup only:

```sh
cp .env.example .env
```

Edit `.env`: replace DB_PASSWORD and JWT_SECRET before starting your local environment.
JWT_SECRET must be a Base64-encoded secret of exactly 32 decoded bytes; generate a new value with
`openssl rand -base64 32` and put it only in your local file. Keep existing environment
files and database volumes when resuming an existing setup. Never put secrets in VITE_*.

```sh
# Validate without printing interpolated credentials, then start your local PostgreSQL.
docker compose config --quiet
docker compose up -d postgres
# Spring does not automatically load the root .env: export its shell-compatible values.
set -a
. ./.env
set +a
cd backend
./mvnw spring-boot:run
```

The checked-in Compose file binds PostgreSQL to 127.0.0.1:5434; use DB_HOST=localhost,
DB_PORT=5434 with this setup. DB_NAME, DB_USERNAME and DB_PASSWORD must match Compose.
Spring listens on port 8080. Flyway applies migrations and Hibernate validates mappings.
Compose stores local data in a persistent volume; it is not the disposable test database.

In another terminal, from the repository root:

```sh
cd frontend
nvm use                 # If nvm is installed; otherwise use the pinned Node version.
npm ci
npm run dev
```

Open http://127.0.0.1:5173. Defaults proxy /api to http://127.0.0.1:8080, without a frontend
environment file. For overrides, copy frontend/.env.example to frontend/.env only on first
setup, edit it and restart Vite. Public registration creates CUSTOMER users; administrator
screens require an existing eligible ADMIN. There is no public admin-provisioning API.
Use the disposable browser suite for reproducible administrator journeys.

Production requires serving frontend/dist with SPA fallback and routing /api to Spring,
or configuring a supported absolute API base with backend CORS separately. Vite dev/preview
servers are not production infrastructure. The configuration used for the public demo is in
[`infrastructure/rahti/`](infrastructure/rahti/) with [deployment notes](docs/rahti-deployment.md).

See the [frontend guide](frontend/README.md) for routes, environment variables, security,
exact money, caches, recovery policies and reproducible test commands.

### Backend environment reference

Values are exported to Spring; Compose reads the root `.env` for its PostgreSQL and Kafka settings.
The example contains placeholders, not usable signing credentials.

| Variable                 | Example/default             | Purpose                                                  |
| ------------------------ | --------------------------- | -------------------------------------------------------- |
| `DB_NAME`                | `securepay_db` in example   | Required database name; match Compose                    |
| `DB_USERNAME`            | `securepay_user` in example | Required database login; match Compose                   |
| `DB_PASSWORD`            | Replace locally             | Required local database password; match Compose          |
| `DB_HOST`                | `localhost` in example      | Required host for a host-run backend                     |
| `DB_PORT`                | `5434` in example           | Required host port; matches fixed Compose mapping        |
| `JWT_SECRET`             | Replace locally             | Required Base64 signing secret, exactly 32 decoded bytes |
| `JWT_EXPIRATION_SECONDS` | `300`                       | Token lifetime in seconds                                |
| `JWT_ISSUER`             | `securepay`                 | Validated issuer                                         |
| `JWT_AUDIENCE`           | `securepay-api`             | Validated audience                                       |

### Event pipeline observability (Milestone 6.6)

Micrometer/Prometheus export, cached Kafka readiness and durable backlog/retry/quarantine
metrics extend the existing recovery paths. Forward-only V7 adds immutable repair audit
and replay metadata while preserving V1–V6 and first publication timestamps.
Only root health is public (status only);
management details, metrics, info and Prometheus require a current active ADMIN JWT.
Audited exact-byte redrive is an internal administrator application operation, with no
public endpoint or automatic hold release. Async admission stays off. See the
[operating and recovery guide](docs/event-pipeline-operations.md) for access rules,
metrics, sampling, repair procedure and deployment limits. No monitoring stack is installed.

### Optional Kafka foundation (Milestone 6.2)

The pinned `apache/kafka:4.4.0` single-node KRaft broker has persistent storage, a
health check, a loopback host listener (`localhost:9092`) and a Compose-network listener
(`kafka:19092`). No ZooKeeper is required. Start only this service when needed:

```sh
docker compose up -d --wait kafka
```

Set `SECUREPAY_KAFKA_ENABLED=true` in the backend environment and restart Spring to
explicitly provision the six configured topics. The default is `false`, so ordinary
backend startup and financial tests do not contact Kafka. Enabling infrastructure
**does not enable asynchronous payments or consume fraud results**. Typed request/terminal/
diagnostic publication requires the separate `OUTBOX_PUBLISHER_ENABLED=true` flag;
result consumption requires `FRAUD_CONSUMER_ENABLED=true`. These do not authorize admission.
Keep `TRANSFER_ASYNC_ENABLED=false`; a real scorer and separately approved DB cutover are
still required. The Phase 6 report lists all defaults; no production enablement is implied.
Kafka unavailability is nonfatal to backend startup; inspect logs and verify topics.

See [Kafka setup, settings and isolated tests](docs/kafka-local-setup.md) and
[the event-driven design](docs/event-driven-architecture.md). See the
[outbox publisher guide](docs/outbox-publisher.md) for Milestone 6.3 migration, sequencing,
acknowledgements, retries and recovery. Local RF=1/plaintext is
for development only; secure replicated deployment remains future work.

### Asynchronous transfer foundation (Milestone 6.4)

V5 adds workflow/assessment persistence, an approved-policy catalog, atomic transfer request
acceptance and database fraud gates. **No asynchronous cutover or automatic approval is enabled.**
`TRANSFER_ASYNC_ENABLED=false` and database mode SYNCHRONOUS preserve current behavior.
The flag alone cannot cut over the database; no default policy or verdict is seeded.

After a separately approved, one-way database cutover and consistent node configuration,
new transfers return 201 PENDING after atomically persisting their request; matching
replay returns 200/current status without posting. Every gated posting must consume a
valid low-risk assessment and pass fresh financial checks. Funding stays synchronous.
See [async foundation and readiness requirements](docs/asynchronous-transfer-foundation.md).
Milestone 6.5 adds an opt-in fraud-result consumer and transactional inbox; no real scorer
or live cutover is supplied. See [consumer validation and recovery](docs/fraud-result-consumer.md).
Admission remains disabled until separate model/security/operating readiness is approved.

## REST endpoints

All protected routes use `Authorization: Bearer <access-token>`. Actor identity comes
only from the validated JWT, with current database eligibility checks.

| Method     | Route                                                                                                        | Access                                                          |
| ---------- | ------------------------------------------------------------------------------------------------------------ | --------------------------------------------------------------- |
| POST       | `/api/auth/register`                                                                                         | Public registration                                             |
| POST       | `/api/auth/login`                                                                                            | Public login; CSRF required                                     |
| GET        | `/api/auth/csrf`                                                                                             | Public CSRF bootstrap; no-store                                 |
| POST       | `/api/auth/refresh`                                                                                          | Refresh cookie + CSRF; rotated session credentials              |
| POST       | `/api/auth/logout`                                                                                           | Refresh cookie + CSRF; server revocation, 204                   |
| GET        | `/api/users/me`                                                                                              | Authenticated user                                              |
| POST / GET | `/api/accounts`                                                                                              | Active CUSTOMER; create/list owned accounts                     |
| GET        | `/api/accounts/{id}`                                                                                         | Owned account                                                   |
| POST       | `/api/payments/transfers`                                                                                    | Active CUSTOMER owning source account                           |
| GET        | `/api/payments/{id}`                                                                                         | CUSTOMER owning source or destination account                   |
| GET        | `/api/payments`                                                                                              | Paginated, ownership-scoped payments                            |
| GET        | `/api/accounts/{id}/transactions`                                                                            | Paginated, owned ledger history                                 |
| POST       | `/api/admin/payments/funding`                                                                                | Active ADMIN; simulated funding                                 |
| GET        | `/api/admin/payments/{id}`                                                                                   | Active ADMIN; payment inspection                                |
| GET        | `/api/admin/status`                                                                                          | ADMIN access check                                              |
| GET        | `/api/admin/fraud-reviews`                                                                                   | Active ADMIN; filtered, paginated queue                         |
| GET        | `/api/admin/fraud-reviews/{id}`                                                                              | Active ADMIN; investigation                                     |
| POST       | `/api/admin/fraud-reviews/{id}/approve`                                                                      | Active ADMIN; justification-only decision                       |
| POST       | `/api/admin/fraud-reviews/{id}/reject`                                                                       | Active ADMIN; justification-only decision                       |
| GET        | `/api/admin/audit-logs`                                                                                      | Active ADMIN; filtered, append-only audit history               |
| GET        | `/actuator/health`                                                                                           | Public health status only                                       |
| GET        | `/actuator/health/**`, `/actuator/info`, `/actuator/metrics`, `/actuator/metrics/**`, `/actuator/prometheus` | Current active ADMIN; all other management paths/methods denied |

Financial POSTs require exactly one nonblank `Idempotency-Key` of at most 128 Java
string characters. Keys are scoped by actor and payment type. Matching requests reuse
the original payment; changed financial data returns 409. New resources return 201,
replays 200, with Location and Idempotent-Replay headers. A new REJECTED payment also
returns 201: clients must inspect status/failureCode to determine the financial result.

Review decisions use intrinsic `(review, action, reviewer, normalized justification)`
idempotency, not a financial Idempotency-Key. Approval is not financial completion.
See [the review/audit API](docs/fraud-review-api.md) for 200/replay, 409 conflicts,
validation, no-store DTOs and separate execution state.

See [the payment API contract](backend/docs/payment-api.md) for request bodies,
validation, authorization, error responses, recovery, and response fields. History
pages default to 20 rows, cap at 100, and sort by createdAt then UUID descending.
Payment lists include intents/outcomes; transaction history contains only committed
ledger postings. Missing and non-owned customer resources return the same 404.

## Accounting and database guarantees

Flyway owns schema creation; Hibernate validates mappings. Existing migrations are
preserved: V1 creates users, V2 creates bank_accounts, and V3 adds payments,
ledger_accounts, ledger_journals, ledger_entries, and outbox_events. V4 adds durable outbox transport, sequencing, leases and sanitized
quarantine metadata. V5 adds fraud-policy/workflow/assessment persistence, explicit DB
cutover control and fraud gates. V6 adds inbox, immutable decision bindings and bounded
retry tasks; V7 adds immutable repair audit and protected replay metadata. V8 adds immutable
acceptance balance snapshots, v2 request contracts and strict threshold/domain posting gates. Default
synchronous behavior and earlier financial constraints are preserved. V9 adds one
assessment-correlated review per payment and canonical append-only audits, with safe
pending-only backfill. V10 adds audit-linked fenced execution intents and human-review
posting gates without changing ML evidence. V11 adds authentication sessions and refresh digests. V12 records privileged administrator provisioning without changing review audit. Applied V1–V12 must not be edited; future schema changes require forward migrations. V3 safely
backfills zero-balance accounts and refuses nonzero legacy balances; those require a
separate, explicit opening-accounting migration. New account creation provisions its customer ledger atomically.

Money uses BigDecimal and database numeric constraints for exact cents, finite values,
positive payment amounts, nonnegative customer balances, and overflow protection.
Customer balances represent liabilities: credits increase them and debits reduce them.
A transfer debits the source liability and credits the destination liability.
Simulated funding debits SIMULATED_CLEARING_EUR (a system asset) and credits the customer
liability; this models accounting, not external cash settlement.

Database constraints and deferred triggers require one matching, balanced, two-line
journal per completed payment, no journal for pending/rejected payments, and equality
between customer balances and ledger credits minus debits. Journals and entries are
immutable, with no additions after the journal's creating transaction commits. Payment
identity and terminal states are immutable. Unique actor/type/key and payment/journal
constraints prevent duplicate requests and financial posting.

## Transactions and idempotent recovery

Acceptance commits a durable PENDING intent independently of posting. Posting locks
the payment, then shared user rows in PostgreSQL UUID order, then account rows in UUID
order. Transfer acceptance also orders shared account locks before foreign-key checks.
Posting atomically commits ledger lines, both applicable balances, payment completion,
and an outbox event. Business rejection is durable and has no financial journal.
Deadlock/serialization failures permit at most three total posting attempts.
Optimistic versions remain an additional JPA safeguard.

Infrastructure rollback leaves a recoverable intent. REST posting failures return a
safe 503 with payment Location/replay metadata; retry the identical request with the
same key. If a commit acknowledgement was lost, GET the payment to determine its actual
state. Acceptance failures before commit return 503 without a resource Location.
Phase 6's opt-in relay publishes persisted request/terminal/diagnostic records after
commit using original IDs/bytes and per-payment sequences; delivery is at least once.
Only async acceptance creates assessment requests. The validated result consumer atomically
commits inbox/decision/posting/outcome before acknowledging Kafka; its background core joins
the caller transaction. Gated transfers cannot post before valid LOW_RISK assessment and
fresh checks. The existing bounded retry worker can recover durably deferred posting work.
Other PENDING intents, holds and review are not automatically approved or reset.

## Verification

**Current Phase 8 evidence (2026-12-22, Milestone 8.7): 1,522 passing tests** — 676 backend,
385 frontend, 328 fraud-service, 26 offline ML, 5 HTTP, 57 synchronous browser and 45
asynchronous review browser checks. **26 reconciliation checks passed with zero discrepancies**;
80 transfers matched 80 durable assessments and both outboxes drained. These are reused
verified results, not suites rerun for documentation finalization. See the
[completion report](docs/phase-8-completion.md#verified-validation-evidence--reused-not-rerun)
and [detailed integration evidence](docs/phase-8-integration-review.md).
Earlier Phase 4–7 results below retain their original dated scope.

Requirements: Java 21 and a running Docker-compatible engine. PostgreSQL 17
and Kafka 4.4.0 Testcontainers plus the Maven wrapper provide isolated test infrastructure.
The commands below are reproducible instructions; 6.8 references verified 6.7 results and
runs documentation checks only.

```sh
cd backend
./mvnw test
# Real TCP HTTP smoke only, with disposable PostgreSQL:
./mvnw -Dtest=FinancialHttpSmokeTest test
# Real HTTP + Kafka + disposable async cutover + synthetic test-only results:
./mvnw -Dtest=EventDrivenPaymentHttpIntegrationTest test
```

Phase 4/5 baseline verification on 2026-12-17: **298 tests passed; 0 failures, 0 errors,
0 skipped**. Coverage includes monetary bounds, migrations, constraints, ownership,
authorization/replay, concurrent duplicate and conflicting requests, simultaneous
spending, opposite-direction transfers, PENDING recovery, rollback/commit failures,
ledger reconciliation, pagination, and safe response fields.

The real HTTP smoke registers an administrator and two customers with generated
credentials, bootstraps admin privileges only in its disposable database, logs in,
creates accounts, funds EUR 100, and transfers EUR 25.30. It verifies replays,
insufficient funds, isolation and both histories. Final balances are EUR 74.70/25.30,
with 3 payments, 2 journals, 4 entries, 3 consistent outbox events and no reconciliation
violations. No development data or credentials are used.

Milestone 6.2 verification on 2026-12-17: `./mvnw test` passed **306 tests**, including
8 new configuration/Kafka integration checks, with zero failures/errors/skips. An isolated
Compose smoke verified healthy startup, host/container listeners and persisted messages
after container recreation. See [Kafka validation](docs/kafka-local-setup.md#validation-recorded-on-2026-12-17).

Milestone 6.3 verification on 2026-12-17: `./mvnw clean test` passed **360 tests**,
zero failures/errors/skips, including 54 new outbox checks and the unchanged financial
regressions. Historical V3 upgrade, Kafka publication/failure/recovery, concurrent claims,
lease fencing and duplicate delivery after acknowledgement-tracking failure passed.
See [publisher validation](docs/outbox-publisher.md#validation-recorded-on-2026-12-17).

Milestone 6.4 verification on 2026-12-17: `./mvnw clean test` passed **386 tests**,
zero failures/errors/skips. The 26 additions cover async configuration, atomic acceptance,
idempotency, exact request publication, fraud gates, direct SQL bypass, expiry, concurrent
approved spending and approval/posting rollback. Default funding/transfers, the financial
HTTP smoke and earlier publisher regressions also passed. V1–V4 remain unchanged.

Milestone 6.5 verification on 2026-12-17: `./mvnw clean test` passed **451 tests**,
zero failures/errors/skips. The 65 additions cover 37 Kafka/PostgreSQL consumer cases,
17 strict validation cases and 11 configuration cases. Results include commit/offset
failure redelivery, durable deduplication, bounded retries, safe DLQ and startup without a
broker. The consumer flag and async admission default off; no policy/scorer is seeded.
See [consumer operating guide](docs/fraud-result-consumer.md).

Milestone 6.6 verification on 2026-12-18: `./mvnw clean test` passed **495 tests**,
zero failures/errors/skips. The 44 additions cover pipeline metrics/logging/health,
secure management endpoints, broker-outage funding compatibility and audited redrive
identity, concurrency, rollback and fraud-gate preservation. V1–V6 remain unchanged;
V7 applies successfully in isolated PostgreSQL tests. Admission stays off. See the
[operating guide and limits](docs/event-pipeline-operations.md).

Milestone 6.7 final verification on 2026-12-18: `./mvnw clean test` passed **510 tests**,
zero failures/errors/skips. Fifteen real HTTP/PostgreSQL/Kafka journeys passed all 225
independent reconciliation checks, including outages, rollback, audited replay, concurrency,
expiry and late insufficient funds. These verified results are reused for documentation-only
6.8; no suite was rerun. See the [financial integrity review](backend/docs/event-driven-financial-integrity-review.md)
and [Phase 6 completion report](docs/phase-6-completion.md).

### Frontend and browser verification

```sh
cd frontend
npm ci
npm run lint
npm run typecheck
npm test
npm run format:check
npm run build
npx playwright install chromium firefox webkit
# Five real-HTTP API-module checks against an isolated backend:
python3 scripts/auth-integration.py
# Those checks plus the complete browser matrix and SQL reconciliation:
npm run test:fullstack
```

Phase 5 final verification on 2026-12-17: **298 backend + 312 frontend + 5 real-HTTP +
57 browser checks passed**. Lint, strict type checking, formatting and production build
pass. SQL verifies 130 balanced journals, 260 entries and 142 outbox events across 143
payments, with zero reconciliation mismatches. These results include browser repetitions,
not 672 distinct business scenarios.

The full-stack runner creates its own PostgreSQL container, temporary backend build and
independent Vite proxy/cache; it does not reuse development databases or stop development
processes. Test administrator provisioning occurs only in that disposable database.
Direct test:integration/test:e2e commands require runner-owned fixtures and must not be
pointed at development/production data. See the [Phase 5 completion report](frontend/docs/phase-5-completion.md)
for final counts, performance/accessibility evidence, branch review and limitations.

## Documentation and technical debt

- [Phase 9 completion, regression results and deployment prerequisites](docs/phase-9-completion.md)
- [Phase 8 completion, validation and Phase 9 handoff](docs/phase-8-completion.md)
- [Review architecture and migrations](docs/fraud-review-architecture.md)
- [Review decisions and recovery](docs/fraud-review-decisions.md)
- [Review and audit API](docs/fraud-review-api.md)
- [Phase 6 completion and Phase 7 boundary](docs/phase-6-completion.md)
- [Event-driven financial integrity review](backend/docs/event-driven-financial-integrity-review.md)
- [Fraud-result consumer, inbox and recovery](docs/fraud-result-consumer.md)
- [Async transfer foundation and cutover boundary](docs/asynchronous-transfer-foundation.md)
- [Transactional outbox publisher](docs/outbox-publisher.md)
- [Event observability and audited redrive](docs/event-pipeline-operations.md)
- [Frontend setup and architecture](frontend/README.md)
- [Phase 5 completion report](frontend/docs/phase-5-completion.md)
- [Browser and financial integration review](frontend/docs/milestone-5.9-review.md)
- [Account management](backend/docs/account-management.md)
- [Payment API contract](backend/docs/payment-api.md)
- [Financial integrity and HTTP review](backend/docs/financial-integrity-review.md)

Default synchronous PENDING recovery uses the original eligible actor. Async DEFERRED
posting and approved-review execution have bounded background recovery. Generic PENDING
recovery, reassessment, automatic HELD release and adoption of old metadata-only decisions
remain unimplemented; approved metadata alone never grants posting authority.
REQUIRES_NEW commits independently of caller transactions and needs careful lock/pool
composition. Application-specific lock timeouts, rate limits and quotas remain absent.
Database deployment still needs restricted runtime roles separate from schema owners.
Ledger reconciliation and deep exact-count offset pages may be costly at scale;
concurrent inserts can shift page boundaries. Fingerprint changes need backward
compatibility because no format version is stored. Filter-level security errors retain
Spring Security's format. Fee/split journals, reservations, reversals, account-status
modification APIs and public admin provisioning are not implemented.

## Phase 7 — implemented assessor and activation boundary

The [offline training pipeline](ml/README.md), [trusted-model inference service](ai-service/README.md),
[v2 snapshot contracts](docs/payment-fraud-event-contracts.md), [Python Kafka transport](docs/python-kafka-integration.md),
[durable risk recovery](docs/risk-failure-recovery.md) and opt-in fraud containers are implemented.
MLflow remains offline, the model is mounted read-only and Python never writes financial data.
See [container operations](docs/fraud-container-operations.md) and the historical
[Phase 7 integration review](docs/phase-7-integration-review.md). No live cutover or
production deployment is authorized; the Phase 7 review-release deferral was completed in Phase 8.

## Phase 8 — complete: fraud review and audit management

V9 automatic reviews/audits and V10 durable execution authority connect the real scorer to
current-admin decisions and the existing shared ledger engine. Approval/audit/intent commit
before posting; rejection commits atomically with its audit, terminal payment and outbox,
without a journal. Original ML verdicts/inbox evidence and financial constraints are preserved.
Thirty-second lease fencing, five bounded claims and controlled holds prevent duplicate or
unauthorized recovery. Funding remains synchronous and fraud-exempt.

The admin UI provides `/admin/fraud-reviews`, `/admin/fraud-reviews/:id` and `/admin/audit-logs`
with real investigation data, validated filters, mandatory justification, exact retries and
actor-isolated uncertainty recovery. Customer results/history/details show safe processing,
review, completed or unsuccessful lifecycle states with bounded GET refresh and balance/
transaction invalidation only after confirmed completion. No private ML/admin evidence is
exposed to customers. See [admin UI](frontend/docs/fraud-reviews.md),
[customer lifecycle](docs/customer-payment-lifecycle.md) and [REST contracts](docs/fraud-review-api.md).

All Phase 8 milestones are complete; the [completion report](docs/phase-8-completion.md)
consolidates migrations, transaction boundaries, 1,522 tests, 26 zero-discrepancy checks,
confirmed fixes, operational limits and remaining debt. Reproduce isolated verification with
`python3 ai-service/docker/verify-payment-lifecycle.py --phase8 --browser`; never target
development data or treat test policies as live approval.

**Phase 9 is complete:** 9.1–9.7 cover the threat model, sessions, API/role/secret
controls, hardened images, gated CI/image publication, monitoring and a full regression of
1,605 tests plus 34 infrastructure checks on 25 December 2026. CI and CodeQL pass on `main` and images are published to GHCR.
No asynchronous cutover is authorized. See
[Phase 9 completion](docs/phase-9-completion.md).

**Phase 10 is in progress:** the core app was deployed to CSC Rahti on 26 December 2026
([deployment notes](docs/rahti-deployment.md)). The fraud flow is not deployed.

## Phase 9.2 authentication and session management

PostgreSQL-backed sessions and hashed, rotating refresh credentials are implemented in V11.
Five-minute access JWTs remain memory-only in the browser; backend requests require both
current user eligibility and a live session. HttpOnly/Secure/Strict refresh cookies support
restoration and server logout, protected by CSRF and exact Origin/CORS rules. No financial
POST is automatically retried, and existing uncertain-payment recovery is preserved.
See [session contracts, local HTTP setup, tests and limitations](docs/authentication-sessions.md).
For loopback HTTP development set `AUTH_COOKIE_SECURE=false` explicitly in the backend
environment; use HTTPS with Secure cookies outside loopback. Phase 9 has seven milestones;
[PLAN.md](PLAN.md) tracks focused evidence and the remaining work. Async admission stays off.

## Phase 9.3 API security and management

Bounded process-local rate limits return JSON 429 with Retry-After. Requests have strict JSON,
body/parser bounds, safe authentication errors and security headers. Administrator creation
and migrations are offline commands; V12 records append-only provisioning evidence. The
`deployment` profile enforces runtime database restrictions and authenticated transport
configuration. Existing Compose volumes/ports and development data remain untouched.
See [setup, commands, grants, secrets and deployment limitations](docs/api-security-and-deployment.md).
Remote TLS/ACL deployment and full regression remain separate qualification; async stays off.

## Phase 9.4 containers and CI

Backend/frontend/fraud images use multi-stage builds, pinned base digests, non-root execution
and health probes. The opt-in `compose.container.yaml` stack uses separate database roles,
external file secrets, read-only app containers and a same-origin Nginx frontend. Base local
Compose behavior and development data remain unchanged. See [container setup and CI](docs/containers-and-ci.md).

GitHub Actions validates Java, React, Python, offline ML and containers in parallel. Successful
trusted main pushes may publish versioned amd64/arm64 images to GHCR; PRs do not receive
publishing authority. CI does not deploy to Rahti; async admission stays off. Security scanning now gates publication (see below).

## Automated security checks (9.5)

CI includes CodeQL for Java, TypeScript/JavaScript and Python; checksum-pinned Trivy scans
source dependencies/secrets, configuration and both architectures of each deployable image.
Dependabot proposes weekly updates. CycloneDX SBOMs and sanitized findings accompany the
exact scanned archives; publication cannot rebuild past the gates. HIGH/CRITICAL findings
(including unfixed findings) block unless covered by a reviewed, exact, expiring exception;
secrets always block. Current fraud-image scans report 53 HIGH and zero CRITICAL findings on both architectures;
these are now covered only by [reviewed 30-day exceptions](docs/security-exceptions.md). See the [remediation and package inventory](docs/fraud-container-security.md). Hosted checks
and GHCR delivery remain unverified locally. See [policy, local evidence and commands](docs/security-scanning.md).

## Monitoring and observability (9.6)

An opt-in [monitoring overlay](docs/monitoring-and-observability.md) adds internal Prometheus,
a minimal authenticated loopback Grafana and three provisioned dashboards for performance,
payments and fraud. Dedicated file-backed scrape credentials grant no financial API access.
Metrics use bounded labels and aggregate committed states; allowlisted structured logs correlate
HTTP/payment/Kafka work without customer data or credentials. Async remains disabled.
The gate rejects CRITICAL, fixable HIGH and unreviewed findings. Fraud OS exceptions expire
22 January 2027; monitoring image findings receive no exceptions and can still block publication.
