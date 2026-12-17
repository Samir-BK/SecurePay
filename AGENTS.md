# SecurePay — Agent Instructions

## Project purpose

SecurePay is an educational, simulated payment processing platform and full-stack portfolio project. It does not process real money or connect to real banks. Prioritize correctness, security, maintainability and demonstrable engineering depth over feature count. Phases 1–5 are implemented within their documented scope; Phase 6 has a 6.1 architecture design and 6.2 Kafka infrastructure/configuration; event processing, asynchronous cutover and later phases remain unimplemented roadmap items.

## Repository and architecture

- `backend/`: Java 21, Spring Boot, Maven, Spring Security/JWT, Spring Data JPA, Flyway and PostgreSQL. Read `backend/pom.xml` and Maven wrapper configuration for authoritative versions.
- `frontend/`: React, TypeScript, Vite, MUI/Emotion/icons, TanStack Query, Axios, React Router, React Hook Form, Zod and lossless-json. Exact resolved versions are in `frontend/package-lock.json`; the preferred Node version is in `frontend/.nvmrc`.
- Actual documentation/tests live in `README.md`, `backend/docs/`, `docs/event-driven-architecture.md`, `docs/kafka-local-setup.md`, `frontend/README.md`, `frontend/docs/`, `backend/src/test/`, colocated frontend tests, `frontend/src/integration/` and `frontend/e2e/`. `frontend/scripts/` contains the isolated full-stack runner and bundle measurement. `compose.yaml` supplies PostgreSQL 17 and a pinned local Kafka 4.4.0 KRaft broker; the backend Kafka foundation is opt-in and does not change payment execution.
- `ai-service/`, `ml/`, `infrastructure/`, root `tests/` and `.github/workflows/` currently exist as empty filesystem scaffolding, with no tracked implementation or workflows. Do not describe them as implemented services, deployment infrastructure or CI. Empty, untracked scaffolds may be absent from a fresh clone.
- Use package-by-layer in `com.securepay`: controller, service, repository, entity, dto (request/response), mapper, security, config, exception and enums. The existing `event/` folder is empty scaffolding, not an implemented event package; retain it as the intended layer for future approved event contracts. Do not reorganize into package-by-feature.
- Controllers handle HTTP contracts; services own business logic and transactions; repositories handle persistence. Use explicit DTOs and manual mappers. Do not expose entities directly.
- Frontend layers are api, assets, components, config, context, hooks, layouts, pages, routes, schemas, theme, types and utils. Reuse these conventions.
- Inspect actual source, dependency versions, API contracts, migrations and existing tests before making changes. Repository evidence takes precedence over stale documentation; report discrepancies. See [PLAN.md](PLAN.md) for verified scope and [the frontend guide](frontend/README.md) for operational details.

## Financial invariants

- EUR only; exact decimal arithmetic using BigDecimal in Java and lossless JSON/bigint cents in TypeScript. Never use floating point for monetary calculations. Reject fractional cents and invalid amounts. Individual amounts/balances are bounded by 99,999,999,999,999,999.99 EUR; frontend aggregate totals may exceed that individual limit without rounding. Account numbers are strings, distinct from account UUIDs.
- No overdrafts, arbitrary balance edits or real settlement. Simulated funding is administrator-only: debit the SIMULATED_CLEARING_EUR system asset and credit a customer liability. Transfers debit the source liability and credit the destination liability.
- Every completed payment has exactly one balanced journal, currently two immutable entries equal to the payment amount. PENDING/REJECTED payments have no journal. Customer liability balances equal credits minus debits. Preserve database sealing against additions to committed journals and immutable terminal payment states.
- Current acceptance commits a durable PENDING intent independently using REQUIRES_NEW; it does not create a request outbox event. Posting/rejection occurs in a separate transaction. Completed posting atomically updates balances, journal/entries, payment status and its outbox event; durable rejection changes status and records an event without a financial journal.
- Preserve deterministic posting locks: payment, then shared user rows in PostgreSQL UUID order, then account rows in UUID order. Transfer acceptance also orders shared account locks before foreign-key checks. Keep bounded deadlock/serialization retries, optimistic versions, ownership checks and database constraints.
- Preserve actor/payment-type-scoped idempotency, canonical request fingerprints and original keys/payloads on retries. Conflicting reuse must not post money. Never silently retry an uncertain payment with a new key. Account creation has no backend idempotency contract; do not assume exactly-once creation after a lost response.
- Do not edit applied Flyway migrations V1/V2/V3. Add forward migrations with upgrade and regression tests when schema evolution is explicitly authorized.

## Security and frontend

- Derive identity from authenticated JWT, not request-supplied actor IDs. Enforce roles, current user eligibility and account ownership on the backend; frontend guards are not a security boundary.
- Public registration cannot grant ADMIN. The successful login DTO intentionally returns a bearer access token, token type, expiry and safe user DTO. Do not expose password hashes, signing secrets or credentials; do not disclose access tokens outside their intended authentication response or log sensitive request/response DTOs.
- JWT_SECRET must decode from Base64 to exactly 32 bytes, as required by JwtConfig. Preserve issuer/audience/required-claim validation and the existing timestamp-validator clock-skew behavior.
- Preserve memory-only JWT storage, synchronous binding of request credentials, session revisions/stale-response isolation, private query/mutation-cache cleanup, safe redirects and financial recovery markers. Never clear uncertain-payment warnings merely because history was viewed.
- Original confirmed financial intent metadata remains in actor-scoped memory through navigation and original-actor re-login. Only unresolved boolean markers persist in sessionStorage; reload loses key/payload and conservatively blocks replacement. Another actor must not gain access to the original intent.
- Reuse shared UI, validation, accessibility and exact-money utilities. Do not invent unsupported API endpoints, platform statistics, counterparty/admin account lookup or automatic financial retries. Handle a payment's status, not HTTP 201 alone: a newly accepted business rejection also returns 201.
- Keep secrets out of Git. Use environment variables and safe placeholders. Do not access or modify development data during automated tests.

## Event-driven foundation and planned execution

- Current outbox persistence emits PaymentCompleted.v1 and PaymentRejected.v1 only. OutboxEvent has an event UUID, payment/aggregate version, immutable event content, published_at and attempts; the repository can read unpublished rows. Boot-managed Spring Kafka dependencies and opt-in topic/client configuration exist; there is no publisher, business consumer, claim/lease implementation or fraud inference service yet. Ordinary financial tests explicitly disable Kafka provisioning; Kafka integration tests own a disposable broker.
- For the planned architecture, PostgreSQL transactional outbox is the source of durable publication intent. Design Kafka publication/consumption for at-least-once delivery with duplicate delivery, retries and idempotent consumers; configured producer guarantees are infrastructure only; no application event delivery exists until the outbox publisher is implemented.
- Use stable event IDs, versioned contracts and minimal payloads. Do not put credentials or unnecessary PII in events. Current uniqueness is (payment_id, aggregate_version); request/result events, ordering and publication metadata must be designed against existing constraints before implementation.
- Planned transfer flow: accept PENDING and persist a request event atomically; publish to Kafka; Python assesses fraud; backend consumes the result; low-risk transfers may post after fresh eligibility/funds checks; high-risk transfers await authorized review. Request events, fraud-result handling and review state are future contracts, not current payment states or behavior.
- Python must never write balances or ledger entries. AI failure must not silently approve payments. No fund holds initially; recheck funds at posting.
- Preserve current synchronous payment behavior until an explicitly approved migration milestone changes it. Do not accidentally enable both synchronous and asynchronous posting paths. Phase 6 foundation/tests do not authorize a production fake fraud approval or a Phase 7/8 implementation.

## Development workflow

1. Read this file, [PLAN.md](PLAN.md), relevant README/docs and source/tests; inspect branch and working tree.
2. Implement only the requested milestone on the designated branch. Preserve unrelated user changes. Do not switch branches or overwrite work without authorization. Earlier frontend milestones used feature/frontend; do not assume a branch for future phases without the user's direction.
3. Test, review, fix confirmed issues and verify in the same task. Use disposable databases, isolated ports, private build/cache directories and generated test credentials; clean up only resources created by the task. Do not restart or stop existing development processes.
4. Run relevant backend/frontend/integration/browser checks; run full suites for cross-cutting changes and phase completion. Do not weaken tests or suppress warnings to obtain a pass. Use `python3 frontend/scripts/auth-integration.py` from the root (or its frontend-relative form) for real-HTTP checks and `npm run test:fullstack` from frontend for HTTP plus browser checks; internal test:integration/test:e2e commands require runner fixtures.
5. Update relevant documentation and PLAN.md with verified progress, not anticipated success. Distinguish an installed directory scaffold, a proposed design and an implemented/tested capability. Keep historical validation results labeled with their source/date and do not claim a fresh full-suite run when only inspecting reports.
6. Report changed files, design decisions, test commands/results, confirmed fixes, limitations and any skipped checks. Distinguish observed results, source-based inferences and remaining manual verification.

Leave changes uncommitted and unstaged unless explicitly instructed otherwise. Do not stage, commit, push, create a PR or merge as part of implementation milestones by default. Perform separately requested Git operations only within the user's explicit authorization.
