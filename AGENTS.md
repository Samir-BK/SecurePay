# SecurePay — Agent Instructions

## Project purpose

SecurePay is an educational, simulated payment processing platform and full-stack portfolio
project. It does not process real money or connect to real banks. Prioritize correctness,
security, maintainability and demonstrable engineering depth. Phases 1–8 are complete within
their documented scope; Phase 9 — Security Hardening and DevOps: 9.1–9.7 are complete; CI, CodeQL and GHCR publication passed on main on 26 December 2026 (see [Phase 9 completion](docs/phase-9-completion.md)). Publication remains gated by unreviewed/fixable findings and expiring exceptions.
The implemented pipeline includes trusted-model Python inference/Kafka/durable risk storage,
fraud-gated backend execution and authenticated admin review/audit API/UI with safe customer
lifecycle projection. Asynchronous admission remains disabled by default. The one exception
is the public Rahti demo, cut over with maintainer approval on 27 December 2026 (policy
`demo-v1`); this authorizes no other database. No production-qualified deployment is supplied. See
[Phase 8 completion](docs/phase-8-completion.md), [verified 8.7 evidence](docs/phase-8-integration-review.md)
and [PLAN.md](PLAN.md) for scope, historical validation and remaining debt.

## Repository and architecture

- `backend/`: Java 21, Spring Boot, Maven, Spring Security/JWT, Spring Data JPA, Flyway and PostgreSQL. Read `backend/pom.xml` and Maven wrapper configuration for authoritative versions.
- `frontend/`: React, TypeScript, Vite, MUI/Emotion/icons, TanStack Query, Axios, React Router, React Hook Form, Zod and lossless-json. Exact resolved versions are in `frontend/package-lock.json`; the preferred Node version is in `frontend/.nvmrc`.
- Actual documentation/tests live in `README.md`, `backend/docs/`, `docs/event-driven-architecture.md`, `docs/kafka-local-setup.md`, `docs/outbox-publisher.md`, `docs/asynchronous-transfer-foundation.md`, `docs/fraud-result-consumer.md`, `docs/event-pipeline-operations.md`, `docs/phase-6-completion.md`, `backend/docs/event-driven-financial-integrity-review.md`, the `README.md` in each component folder, `frontend/docs/`, `ai-service/docs/`, `ml/docs/`, `backend/src/test/`, colocated frontend tests, `frontend/src/integration/` and `frontend/e2e/`. `frontend/scripts/` contains the isolated full-stack runner and bundle measurement. `compose.yaml` supplies PostgreSQL 17 and a pinned local Kafka 4.4.0 KRaft broker; the backend Kafka foundation is opt-in and does not change payment execution.
- `ml/` contains the offline notebook-based training pipeline; `ai-service/` contains internal trusted-model inference, health/readiness and strict v2 event schemas. Opt-in Kafka consumer/producer/processor integration lives in `ai-service/app/kafka/`; transport defaults off; 7.9.3 adds a separate risk PostgreSQL store, bounded retries, safe DLQ and audited intervention. `infrastructure/` now contains container examples/verification and `.github/workflows/` implements gated component CI/image publication. Root `tests/` remains unused scaffolding. The app, Kafka and fraud service are deployed as a public demo on CSC Rahti from `infrastructure/rahti/`, with async admission on; see [deployment notes](docs/rahti-deployment.md). The opt-in Compose `fraud` profile provides a non-root internal runtime, separate persistent risk database and a one-shot migrator with external file secrets and read-only pinned model mounts; see [container operations](docs/fraud-container-operations.md). This local container foundation does not enable Java async admission or qualify a production deployment.
- Use package-by-layer in `com.securepay`: controller, service, repository, entity, dto (request/response), mapper, security, config, exception and enums. The `event/` layer now contains immutable delivery snapshots, strict request/terminal/result validation and a Kafka sending adapter. Keep financial execution in services; request/result contracts and opt-in ingestion are implemented. Retain the JDBC metadata repositories and caller-joining ledger core; never fake a JWT for background work. Do not reorganize into package-by-feature.
- Controllers handle HTTP contracts; services own business logic and transactions; repositories handle persistence. Use explicit DTOs and manual mappers. Do not expose entities directly.
- Frontend layers are api, assets, components, config, context, hooks, layouts, pages, routes, schemas, theme, types and utils. Reuse these conventions.
- Inspect actual source, dependency versions, API contracts, migrations and existing tests before making changes. Repository evidence takes precedence over stale documentation; report discrepancies. See [PLAN.md](PLAN.md) for verified scope and [the frontend reference](frontend/docs/reference.md) for operational details.

## Financial invariants

- EUR only; exact decimal arithmetic using BigDecimal in Java and lossless JSON/bigint cents in TypeScript. Never use floating point for monetary calculations. Reject fractional cents and invalid amounts. Individual amounts/balances are bounded by 99,999,999,999,999,999.99 EUR; frontend aggregate totals may exceed that individual limit without rounding. Account numbers are strings, distinct from account UUIDs.
- No overdrafts, arbitrary balance edits or real settlement. Simulated funding is administrator-only: debit the SIMULATED_CLEARING_EUR system asset and credit a customer liability. Transfers debit the source liability and credit the destination liability.
- Every completed payment has exactly one balanced journal, currently two immutable entries equal to the payment amount. PENDING/REJECTED payments have no journal. Customer liability balances equal credits minus debits. Preserve database sealing against additions to committed journals and immutable terminal payment states.
- Acceptance commits a durable PENDING intent independently using REQUIRES_NEW. Default synchronous mode creates no request event; async mode atomically creates the workflow, assessment snapshot and PaymentRequested.v2 outbox event with immutable pre-execution balances. Posting/rejection occurs in a separate transaction. Completed posting atomically updates balances, journal/entries, payment status and its outbox event; durable rejection changes status and records an event without a financial journal.
- Preserve deterministic posting locks: payment, then shared user rows in PostgreSQL UUID order, then account rows in UUID order. Transfer acceptance also orders shared account locks before foreign-key checks. Keep bounded deadlock/serialization retries, optimistic versions, ownership checks and database constraints.
- Preserve actor/payment-type-scoped idempotency, canonical request fingerprints and original keys/payloads on retries. Conflicting reuse must not post money. Never silently retry an uncertain payment with a new key. Account creation has no backend idempotency contract; do not assume exactly-once creation after a lost response.
- Do not edit applied Flyway migrations V1/V2/V3/V4/V5/V6/V7/V8/V9/V10/V11/V12. Add forward migrations with upgrade and regression tests when schema evolution is explicitly authorized.

- V8 captures both account balances under ordered shared locks in the acceptance transaction. New v2 requests/results retain existing topic names with explicit schema versions; missing v1 snapshots never default to zero or authorize new posting. LOW_RISK requires an eligible TRANSFER snapshot (`amount <= sender_balance`) and a score strictly below the matched policy threshold; equality requires review. See [current contracts](docs/payment-fraud-event-contracts.md).

## Security and frontend

- Derive identity from authenticated JWT, not request-supplied actor IDs. Enforce roles, current user eligibility and account ownership on the backend; frontend guards are not a security boundary.
- Public registration cannot grant ADMIN. The successful login DTO intentionally returns a bearer access token, token type, expiry and safe user DTO. Do not expose password hashes, signing secrets or credentials; do not disclose access tokens outside their intended authentication response or log sensitive request/response DTOs.
- JWT_SECRET must decode from Base64 to exactly 32 bytes, as required by JwtConfig. Preserve issuer/audience/required-claim validation and the existing timestamp-validator clock-skew behavior.
- Preserve memory-only JWT storage, synchronous binding of request credentials, session revisions/stale-response isolation, private query/mutation-cache cleanup, safe redirects and financial recovery markers. Never clear uncertain-payment warnings merely because history was viewed.
- Original confirmed financial intent metadata remains in actor-scoped memory through navigation and original-actor re-login. Only unresolved boolean markers persist in sessionStorage; reload loses key/payload and conservatively blocks replacement. Another actor must not gain access to the original intent.
- Reuse shared UI, validation, accessibility and exact-money utilities. Do not invent unsupported API endpoints, platform statistics, counterparty/admin account lookup or automatic financial retries. Handle a payment's status, not HTTP 201 alone: a newly accepted business rejection also returns 201.
- Keep secrets out of Git. Use environment variables and safe placeholders. Do not access or modify development data during automated tests.

## Implemented event and fraud-review pipeline

- Outbox persistence emits PaymentCompleted.v1/PaymentRejected.v1 and, in explicitly enabled async admission, PaymentRequested.v2; historical v1 bytes and IDs remain unchanged. OutboxEvent has an event UUID, payment/aggregate version, immutable event content, published_at and attempts; the repository can read unpublished rows. Boot-managed Spring Kafka dependencies and opt-in topic/client configuration exist; an opt-in request/terminal publisher uses immutable V4 transport bytes, independent per-payment sequences, fenced renewable leases, safe retries and a sanitized diagnostic outbox. An opt-in fraud-result consumer uses a stable logical inbox identity, exact-byte hashes, immutable assessment decision bindings and a MANDATORY joining posting core. An internal Python model-loading foundation and opt-in Kafka assessor transport exist, but no production deployment/live cutover is enabled or qualified. Async admission defaults off and requires a separately approved database cutover and real catalog policy; no policy/verdict is seeded. Ordinary financial tests explicitly disable Kafka provisioning and the publisher; Kafka integration tests own a disposable broker. Ordinary financial tests also force the consumer flag off. Dedicated consumer fixtures keep admission false and seed only disposable test policies/results. Ordinary financial tests keep async admission off. The dedicated 6.7 HTTP/Kafka harness exercises one-way cutover only in a verified disposable database and uses test-source-only synthetic decisions. The Phase 7 `ai-service/docker/verify-payment-lifecycle.py --browser` harness additionally verifies actual trusted-model decisions and frontend outcomes using an isolated Spring process/database, containerized risk service and test-owned Kafka; its test-only policy/cutover is not a live approval or runtime seed. See [controlled activation evidence](docs/phase-7-integration-review.md). No test fixture is an application bean or production approval path.
- For the implemented backend pipeline, PostgreSQL transactional outbox is the source of durable publication intent. Design Kafka publication/consumption for at-least-once delivery with duplicate delivery, retries and idempotent consumers; the relay provides at-least-once terminal/request transport, not exactly-once transport. The result consumer commits the database effect/inbox (or durable quarantine/job) before Kafka acknowledgement; it never skips an untracked failure.
- Use stable event IDs, versioned contracts and minimal payloads. Do not put credentials or unnecessary PII in events. V4 uniqueness is (payment_id,event_sequence) plus one terminal event per payment; aggregate_version remains the payment snapshot. V5 adds immutable same-payment assessment links and one request per assessment. Routing is type-checked: requests to payment-requests, terminal events to payment-events. Historical bytes/IDs remain unchanged.
- Implemented opt-in async flow (admission disabled by default): accept PENDING and persist a request event atomically; publish to Kafka; Python assesses fraud; backend consumes the result; low-risk transfers may post after fresh eligibility/funds checks; high-risk transfers create canonical pending reviews and await authorized admin decisions. Request acceptance/persistence is implemented behind the cutover controls. Fraud-result consumption and bounded deferred-result recovery are implemented behind their own disabled flag; review release now uses authenticated canonical audit-linked V10 execution authority; reassessment generation advancement and a production-qualified scorer deployment remain future work. Customer DTOs add safe lifecycleStatus without changing financial status. Public payment states stay unchanged.
- Preserve consumer invariants: same logical event ID plus exact bytes deduplicates; changed bytes or a second bound decision quarantines without changing the first. Unknown/mismatched input cannot hold a healthy unrelated workflow. REVIEW_REQUIRED is never promoted by a low score. Recovery cannot clear existing holds, reset retry budgets or acknowledge without a committed outcome. No committed PROCESSING receipt is allowed.
- Python must never write balances or ledger entries. AI failure must not silently approve payments. No fund holds initially; recheck funds at posting.
- Preserve synchronous default behavior until an explicitly approved cutover changes it. The DB mode is one-way; a node flag cannot bypass a workflow or restore synchronous posting after cutover. All transfer posting/recovery helpers consult the DB gate, including legacy PENDING work; funding is exempt from fraud gating. A gated replay only returns status and must never synchronously post. Do not accidentally enable both synchronous and asynchronous posting paths. Passing Phase 6–8 tests does not authorize fake fraud approval, runtime policy seeding or live activation.

- Python transport must preserve deterministic assessment/event identity and result bytes on replay. Keep auto commit/store disabled; process one request at a time and commit only its explicit next offset after confirmed result delivery. Invalid/expired/unsupported/model-mismatched or failed records stop the worker unready without skipping. Do not reset offsets or invent ERROR/LOW_RISK fallbacks to bypass failure. 7.9.3 risk-owned storage now persists first results/outbox before publication, reuses exact bytes across replay/model changes, and records monotonic retry budgets and fenced leases. A canonical DLQ may acknowledge only its confirmed disposition, then the worker halts unready; no later record is processed. Management-only audited grants cannot reset counters, replace verdicts, extend deadlines or clear backend fraud holds. Deployment/HA qualification remains later scope; see [risk recovery](docs/risk-failure-recovery.md). See [Python transport](docs/python-kafka-integration.md).

## Development workflow

1. Read this file, [PLAN.md](PLAN.md), relevant README/docs and source/tests; inspect branch and working tree.
2. Implement only the requested milestone on the designated branch. Preserve unrelated user changes. Do not switch branches or overwrite work without authorization. Earlier frontend milestones used feature/frontend; do not assume a branch for future phases without the user's direction.
3. Test, review, fix confirmed issues and verify in the same task. Use disposable databases, isolated ports, private build/cache directories and generated test credentials; clean up only resources created by the task. Do not restart or stop existing development processes.
4. For documentation-only Phase 6 finalization, reference the verified 6.7 **510-test** result rather than rerunning suites when the user requests it; distinguish prior evidence from fresh documentation checks. Run relevant backend/frontend/integration/browser checks; run full suites for cross-cutting changes and phase completion. Do not weaken tests or suppress warnings to obtain a pass. Use `python3 frontend/scripts/auth-integration.py` from the root (or its frontend-relative form) for real-HTTP checks and `npm run test:fullstack` from frontend for HTTP plus browser checks; internal test:integration/test:e2e commands require runner fixtures.
   For documentation-only Phase 8 finalization, reuse the verified 8.7 **1,522 tests and 26
   zero-discrepancy reconciliation checks** when instructed not to rerun suites. Label those
   results as prior evidence and distinguish fresh static documentation checks.
5. Update relevant documentation and PLAN.md with verified progress, not anticipated success. Distinguish an installed directory scaffold, a proposed design and an implemented/tested capability. Keep historical validation results labeled with their source/date and do not claim a fresh full-suite run when only inspecting reports.
6. Report changed files, design decisions, test commands/results, confirmed fixes, limitations and any skipped checks. Distinguish observed results, source-based inferences and remaining manual verification.

Leave changes uncommitted and unstaged unless explicitly instructed otherwise. Do not stage, commit, push, create a PR or merge as part of implementation milestones by default. Perform separately requested Git operations only within the user's explicit authorization.

## Phase 8 review/audit foundation

V9 adds assessment-correlated `fraud_reviews` and append-only canonical `audit_logs`.
Accepted REVIEW_REQUIRED processing creates pending review/audit metadata atomically;
backfill records migration-time pending discovery without inventing historical decisions.
Final review metadata is immutable and independent of payment status. The audit service
joins the caller transaction, never an independent commit or fabricated user context.
The original 8.1/8.2 foundation did not include decisions/API/UI; these are now implemented
in 8.3–8.6. Decisions must derive the reviewer from authentication, preserve lock ordering and
all financial/fraud gates, and never rewrite the original ML outcome or treat APPROVED
metadata alone as permission to post. See [review architecture](docs/fraud-review-architecture.md).

## Phase 8.3 decision execution

FraudReviewService derives the operator from authentication and revalidates current
ACTIVE/ADMIN eligibility under globally ordered locks. Approval/audit/execution intent
commits before posting; rejection/audit/terminal payment/outbox commits atomically with
no journal. V10 keeps ML REVIEW_REQUIRED evidence and the original RECORDED inbox immutable;
human authorization is a separate canonical-audit-linked execution intent, never a fake
LOW_RISK verdict. Metadata-only historical approvals are not automatically actionable.
Recovery uses the existing bounded worker and shared posting engine, preserves final
decisions/budgets/leases, and cannot bypass pending/rejected/held reviews, current
eligibility, original deadlines, policy or financial checks. The existing decision REST
API and frontend delegate to this authority; neither changes default admission. See
[Phase 8 completion](docs/phase-8-completion.md) and
[decision architecture](docs/fraud-review-decisions.md).

## Phase 8.4 review API

The five ADMIN-only endpoints under `/api/admin/fraud-reviews` and `/api/admin/audit-logs`
delegate decisions to the existing service. Reads enforce current ACTIVE/ADMIN eligibility,
explicit safe DTOs, no-store responses, typed filters and bounded deterministic pagination.
Review APPROVED and execution DONE must never be treated as payment COMPLETED. Original
ML evidence and financial gates remain unchanged. The implemented frontend is role-guarded
but is not the security boundary; no default admission activation is added. See [API contracts](docs/fraud-review-api.md).

## Completed Phase 8 UI, privacy and validation

Preserve protected admin review queue/investigation/audit routes and mandatory justification.
Approval is not payment completion; execution DONE can mean durable rejection. Original
admin decision retries retain the exact action/reviewer/justification tuple and are isolated
by actor/session. Never turn uncertain outcomes into automatic POST retries or replacement
payments. Customer lifecycle is ownership-scoped PROCESSING/UNDER_REVIEW/COMPLETED/UNSUCCESSFUL;
never expose model probabilities, thresholds, internal assessments, reviewer details,
justifications or audit records to customers. Preserve bounded GET refresh (12 attempts,
five-second gaps), explicit manual fallback and financial-cache invalidation after confirmed
completion. Viewing history must not clear original recovery warnings.

Milestone 8.7 verified real model decisions, actual backend SIGKILL/lease fencing, bounded
retry exhaustion, immutable audit and 26 independent SQL reconciliation checks. Its 1,522
passing tests include backend/frontend/Python/ML/HTTP and 57 synchronous + 45 asynchronous
browser project cases. These are recorded evidence, not tests to claim rerun during docs-only
work. Keep runtime code, configuration, migrations and trusted model/notebooks untouched
for documentation finalization. Manual screen-reader/device and production HA/load/restore
qualification remain incomplete. Phase 9 scope requires a separate implementation request.

## Phase 9.2 authentication/session authority

V11 adds JDBC session/digest persistence. Require JWT `sid` plus current DB session and
user eligibility on bearer requests. Refresh rotates under a session lock; spent-token reuse
commits family revocation before 401. Preserve HttpOnly/Secure/Strict cookies, CSRF/Origin
checks and exact credentialed CORS. Keep access JWTs in memory, serialize auth cookie changes,
and never automatically retry financial POSTs. Same-session renewal must retain actor/revision;
real switches must fence responses and clear private caches. Unconfirmed logout blocks cookie
restoration. See [session contracts](docs/authentication-sessions.md). Preserve V1–V11; schema
changes are forward-only. Phase 9 focused checks are separate from its final full regression.

## Phase 9.3 API and deployment security

Preserve process-local bounded auth/peer/actor rate limits, JSON 429 Retry-After, strict JSON
and body/parser limits. Socket peers are authoritative; never trust arbitrary forwarded IPs.
Security filters return safe DTOs, not decoder/parser/SQL details. Management commands are
explicit offline modes; do not expose admin provisioning over HTTP. V12 provisioning evidence
is append-only and separate from original assessment-correlated review audit. Preserve
runtime-grants.sql column lock privileges, all ledger/fraud gates and immutable history.
The deployment profile requires offline migrations, a restricted runtime role, protected
file/env secrets and verified transport configuration. Never mount migration passwords into
runtime or apply bootstrap/ownership changes to development data. See [9.3 operations](docs/api-security-and-deployment.md).

## Phase 9.4 containers and CI

Use the explicit new-project compose.container.yaml overlay for image smoke tests; never
reset/re-own development volumes. container-local is loopback-only, still checks runtime
privileges and cannot override deployment TLS. Preserve DynamicUpdate bank writes so ORM
posting respects narrow column grants and optimistic locking. No image may bake credentials,
verified model artifacts or MLflow. Use approved read-only fraud model pins; CI synthetic
readiness fixtures never authorize async posting. Keep API proxy paths/cookies/CSRF intact.
GHCR write authority belongs only to the gated non-fork main-push job after every CI job passes;
PR/manual builds are read-only. Pin action SHAs/base digests and preserve amd64/arm64 support.
Rahti deployment and full Phase 9 regression are separate work. See
[container/CI guide](docs/containers-and-ci.md).

## Phase 9.5 security gates

See [scanning policy](docs/security-scanning.md). Preserve CodeQL, Trivy and required CI gates;
publish only exact scanned archives after all checks. CRITICAL, fixable HIGH and all secrets
always block. Unfixed HIGH exceptions must be exact, owned, justified, time-bounded and reviewed.
Never add blanket ignores or upload raw secret-bearing reports. Dependabot updates require
review; preserve the verified model's serialization stack. Fraud-image Debian findings have
[reviewed exact exceptions](docs/security-exceptions.md) expiring 22 January 2027; new monitoring
images receive none. No fixable/critical advisory can inherit these exceptions. Hosted checks are not equivalent to local static validation.

## Phase 9.6 observability

Use only the opt-in monitoring overlay on a new project. Prometheus and the Grafana datasource plugin are rebuilt from pinned source; only the `prometheus` plugin ID may load unsigned (maintainer-approved in 9.7). Do not widen that allow-list. Keep Prometheus internal, Grafana
loopback/authenticated and metrics file credentials independent of user JWTs. Fixed-vocabulary
metrics must never carry IDs/money/model probabilities; review approval is not completion.
Preserve allowlisted JSON logs and context cleanup; no raw messages, stacks, bodies, SQL values
or credentials. Exception prerequisites must pass the container footprint verifier; any new
locale, privileged capability, SQLite input or artifact trust change requires renewed review.
See [operations](docs/monitoring-and-observability.md). No default async activation is authorized.
