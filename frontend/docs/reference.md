# SecurePay frontend — completed through Phase 8

> Detailed reference, including milestone history. Statements dated to a milestone describe
> that time. For an overview and quick start, see the [README](../README.md).

A React/TypeScript banking workspace backed by the actual SecurePay Spring Boot API.
Customer accounts, balances, transfers and histories are real API/ledger data. Administrator
funding creates **simulated money only**; SecurePay does not connect to a real bank.

[Root setup and backend architecture](../../README.md) · [Phase 8 completion](../../docs/phase-8-completion.md) · [Historical Phase 5 completion](phase-5-completion.md)

Phase 8 adds the protected admin review queue/investigation/audit workspace and safe customer
payment lifecycle. Original ML evidence, human approval and financial completion are distinct.
Latest verified 8.7 evidence is **385 frontend tests**, 57 synchronous and 45 asynchronous
browser project cases within **1,522 total tests**, plus **26 zero-discrepancy reconciliation
checks**. Finalization reuses those results; no suites were rerun. Admission stays disabled
by default. Phase 9 security/DevOps is next; see [limitations and debt](../../docs/phase-8-completion.md#activation-boundary-and-remaining-debt).

## Setup

Use Node **24.21.0** (`.nvmrc`) and npm; validation uses npm **11.19.0**. The package
engine range permits compatible Node 22.22.2+, Node 24.15+ within those majors, and Node
26+, but the pinned version is the reproducible development choice.

From the repository root:

```sh
cd frontend
nvm use                # Optional version manager; otherwise select the pinned Node yourself.
npm ci
npm run dev
```

The backend must be running on http://127.0.0.1:8080 for interactive API use. Follow the
[root guide](../../README.md#run-it-locally) for PostgreSQL, backend environment and Maven
startup. Open http://127.0.0.1:5173. Vite proxies `/api`; no frontend `.env` is required
for these defaults. Only copy `.env.example` to `.env` on first setup when overrides are
needed; preserve existing local files. Environment files are ignored by Git.

Registration creates CUSTOMER users and returns no token; sign in afterward. Administrator
pages require an existing active ADMIN. No public admin creation, customer search or
account lookup endpoint exists. For reproducible customer/admin use without development
data, run the disposable full-stack suite below. `python3 scripts/auth-integration.py --review`
keeps synthetic review fixtures running until interrupted; its test-only login details
are defined in that script. It never uses the development database.

## Technology stack

Installed versions are recorded by `package-lock.json`; runtime and test dependencies
are separated. Material UI uses Emotion, and icons are imported by individual module.

| Area                  | Installed versions                                              |
| --------------------- | --------------------------------------------------------------- |
| UI                    | React/React DOM 19.3.1, TypeScript 6.0.3, Vite 8.4.4            |
| Design                | Material UI/Icons 9.6.0, Emotion React 11.14.0 / styled 11.14.1 |
| Navigation/data       | React Router 7.18.7, Axios 1.22.0, TanStack Query 5.108.7       |
| Forms/contracts       | React Hook Form 7.93.0, resolvers 7.0.21, Zod 4.6.7             |
| Exact JSON            | lossless-json 4.3.4                                             |
| Quality               | ESLint 10.17.0, typescript-eslint 8.76.0, Prettier 3.10.3       |
| Unit/component        | Vitest 5.1.2, React Testing Library 16.3.3, jsdom 31.3.0        |
| Browser/accessibility | Playwright 1.66.0, axe-core / @axe-core/playwright 4.14.1       |

TypeScript is strict, including unchecked indexing, exact optional properties, unused
symbols and explicit overrides. ESLint uses typed rules and React Hooks/Refresh checks.
TypeScript 6 is intentional for the installed lint tooling compatibility; no type/peer
safety overrides are required.

## Structure and data flow

```text
src/
  api/          Axios transport, session interceptors, API calls and response decoding
  assets/       Local SVG branding; no external font/image service
  components/   Reusable navigation, dialogs, status/error/loading and financial displays
  config/       Environment validation, query-client factory and owner-scoped query keys
  context/      Authentication and retained transfer/funding intent providers
  hooks/        API queries, mutations, shared payment lifecycle, forms and page titles
  layouts/      Authentication, customer/admin and responsive workspace shells
  pages/        Functional auth, dashboard, account, transfer, history and funding screens
  routes/       Lazy route tree and authentication/role guards
  schemas/      Zod environment, input, DTO, lifecycle and pagination contracts
  theme/        Navy banking theme, contrast, focus and component defaults
  types/        Shared intent/UI/environment types
  utils/        Exact monetary functions, safe error messages and presentation helpers
  test/         Deterministic fixtures, viewport helpers and accessibility regressions
  integration/ Real-HTTP API-module tests and injected fixture types
  App.tsx       Screen error boundary, route announcements and Suspense fallback
  main.tsx      React root, BrowserRouter, providers and outer rendering boundary
e2e/            Playwright journeys, rendered accessibility, native zoom and expiry
scripts/        Disposable stack runner and production bundle graph report
```

`@/` resolves to `src/`. A page calls a query hook, which calls an API module through
the authenticated Axios client. Raw financial JSON is decoded losslessly, validated with
Zod and converted to bigint cents before entering the in-memory query cache. Controllers,
services, transactions, locking and database constraints remain in the backend.

`config/navigation.ts` supplies labels/icons/links; `AppRoutes` maps URLs to lazy
pages, layouts and role guards. Providers sit above those pages so navigation cannot
silently discard a confirmed financial intent. Financial providers load after first
login and then remain mounted through logout for original-actor recovery.

## Routes and API integration

| Frontend route             | Main backend interaction / behavior                                                                      |
| -------------------------- | -------------------------------------------------------------------------------------------------------- |
| `/auth/register`           | Public `POST /api/auth/register`; CUSTOMER registration                                                  |
| `/auth/login`              | Public `POST /api/auth/login`, then authenticated `GET /api/users/me`                                    |
| `/dashboard`               | `GET /api/accounts`; identity from AuthContext, exact total across all statuses, count and account cards |
| `/accounts`                | `GET /api/accounts`; creation dialog uses bodyless `POST /api/accounts`                                  |
| `/accounts/:id`            | Owned `GET /api/accounts/{id}` plus `GET /api/accounts/{id}/transactions`                                |
| `/transfers`               | Details → review/confirmation → result, `POST /api/payments/transfers` and recovery GET                  |
| `/payments`                | Paginated ownership-scoped `GET /api/payments`                                                           |
| `/payments/:id`            | Owned `GET /api/payments/{id}`                                                                           |
| `/admin/dashboard`         | Real `GET /api/admin/status` access check and administrator identity                                     |
| `/admin/funding`           | Simulated EUR funding using `POST /api/admin/payments/funding`                                           |
| `/admin/payments/:id`      | `GET /api/admin/payments/{id}`; inspect a known payment UUID                                             |
| `/admin/fraud-reviews`     | ADMIN queue; validated filters and pagination from GET review API                                        |
| `/admin/fraud-reviews/:id` | ADMIN investigation, original assessment, approval/rejection and safe original decision retries          |
| `/admin/audit-logs`        | ADMIN canonical audit history, supported filters and pagination                                          |

`/` redirects to `/dashboard`, `/admin` to `/admin/dashboard`, `/auth` to `/auth/login`.
`/login` and `/register` redirect to canonical auth paths. Unknown routes show a contextual
not-found page. Guards send guests to sign-in and roles to their own workspace; validated
internal return paths preserve intended destinations without an open redirect.

Payment history includes financial PENDING/COMPLETED/REJECTED records and safe
PROCESSING/UNDER_REVIEW/COMPLETED/UNSUCCESSFUL lifecycle presentation. Account transaction
history shows completed ledger postings only, with incoming credit/outgoing debit signs;
amounts are not running balances. Server pagination uses page/size, defaults to 20,
offers 10/20/50/100 rows, caps size at 100 and bounds offsets to backend integer limits.
Ordering is createdAt then UUID descending. No unsupported server filters are invented.
Accounts use the backend's unpaginated listing. Missing and non-owned customer IDs have
the same safe unavailable presentation. UUIDs and 20-digit account numbers are distinct;
recipient/funding entry requires an account UUID, and account numbers remain strings.

## Environment and production hosting

| Variable                   | Default                 | Scope                                                                        |
| -------------------------- | ----------------------- | ---------------------------------------------------------------------------- |
| `VITE_API_BASE_URL`        | `/api`                  | Public browser build configuration                                           |
| `BACKEND_PROXY_TARGET`     | `http://127.0.0.1:8080` | Vite development-only proxy target                                           |
| `SECUREPAY_VITE_CACHE_DIR` | `node_modules/.vite`    | Optional runner-owned temporary Vite cache; not normal browser configuration |

Zod validates the public base URL and proxy target at dev/build startup. The API base
supports root-relative paths or absolute HTTP(S) URLs without credentials, query strings
or fragments; blank/unsupported/protocol-relative values fail. Trailing slashes are
normalized. Restart Vite after editing environment values. `VITE_*` values are public:
backend DB passwords and JWT signing secrets belong only to backend/Compose settings,
listed in the [root `.env.example`](../../.env.example).

Build with `npm run build`; generated `dist/` is ignored. A production host must serve
static assets with a fallback to `index.html` for SPA routes and forward `/api` to the
backend, or provide an appropriate absolute API base plus separately configured backend
CORS. The Vite proxy is development infrastructure only; for the deployed setup see the
[Rahti deployment notes](../../docs/rahti-deployment.md).
`npm run preview` previews local production assets on port 4173; it is not a production
server. The normal dev server binds loopback port 5173 with strict port selection.

## Authentication, authorization and session lifecycle

AuthProvider restores cookie-backed sessions, renews short-lived access JWTs and revokes
sessions on logout. Access JWTs stay in memory; refresh credentials are HttpOnly cookies,
never Web Storage. Private requests bind actor/revision synchronously; same-session renewal
preserves in-flight financial results while a real actor switch fences late responses.
Login/refresh/logout bootstrap CSRF and use the serialized credentialed auth client. Other
APIs require bearer authority. Renewal can replay GET/HEAD once; financial POSTs are never
automatically retried. Current database role/status/ownership remains the security boundary.

Only unresolved financial/review booleans and an unconfirmed-logout boolean may persist in
sessionStorage. Reload restoration never invents or clears an original financial intent.
Explicit login/logout invalidates other tabs without sharing tokens. Server-logout failure
blocks automatic restoration and displays a warning. See the [complete session contract](../../docs/authentication-sessions.md)
for strict refresh reuse handling, Web Locks fallback, HTTPS and loopback setup, limits and
focused test commands. There is no public administrator provisioning API.

## Exact money and caches

Financial responses bypass native Axios JSON parsing: lossless-json retains numeric
lexemes, Zod validates EUR/range/precision/lifecycle, and helpers produce bigint cents.
Input accepts positive decimal amounts with at most two places and a maximum individual
amount/balance of **99,999,999,999,999,999.99 EUR**. No monetary arithmetic uses Number,
parseFloat or toFixed. Request amounts are serialized as exact decimal JSON literals.
`Intl.NumberFormat` formats the bigint integer part; cents are inserted exactly. Totals
can exceed an individual database limit without rounding. Malformed data fails safely.
Pagination indices alone may become bounded JavaScript numbers; record totals use bigint.

Query keys include the authenticated owner/admin ID, resource identity and pagination.
Account/history/admin reads consume cancellation signals, have staleTime 0, and refetch
on mount/window focus. At most one automatic retry is allowed for network/5xx Axios read
errors; authorization and schema failures are not retried. No previous-owner placeholder
data is shown. Mutations never automatically retry. Account creation invalidates account
queries; transfer outcomes invalidate the owner's accounts/payment/transaction histories.
Funding invalidates that administrator's payment cache. It cannot update a different
customer browser's cache: the customer must refocus, remount or manually refresh. No
balance subscription or background polling is implemented.

## Idempotency and uncertain outcomes

Transfers and funding require a review step and one cryptographically random key per
confirmed intent. A shared lifecycle hook freezes the original payload, prevents concurrent
submission, verifies returned payment identity/fields and retains the original key on
explicit retry. Server keys are scoped to actor and payment type. New payments return
201; replay returns 200 with Idempotent-Replay metadata. **A new business rejection also
returns 201**: the payment status/failureCode determines the financial outcome.

Acceptance and posting are independent backend transactions. A PENDING intent can survive
an infrastructure failure. Completed posting atomically updates balances, balanced ledger
entries, payment status and outbox. UI behavior follows that contract:

1. Known unresolved IDs support read-only status checks. Before explicit retry, fetch the
   known payment; replay the same POST only if it remains pending. A known terminal result
   needs no second financial POST.
2. A lost response without an ID remains uncertain: explicit retry uses the original body
   and key. Timeout, network loss or a similar/absent history row does not establish failure.
3. Confirmed request/retry metadata stays in actor-scoped memory and is not persisted to
   browser storage. Fetched payment data also uses the private query cache. Navigation
   and original-actor re-login preserve the original intent. Another user cannot view or retry
   them. Financial providers deliberately survive logout; private API caches do not.
4. sessionStorage holds only `securepay.transfer.unresolved` / `securepay.funding.unresolved`
   boolean markers. Reload loses the key/payload; the marker conservatively blocks replacement.
   Do not clear storage, generate a new key or reload as a recovery method. Independently
   verify the original outcome with the original eligible actor/administrator.
5. Conflicting keys and blocked authorization/validation outcomes do not permit unsafe
   replacement. An explicit new intent is available only after a confirmed terminal result.
   Viewing history/details never automatically resolves a warning. Missing recovery data
   can require support and remains technical debt; no background recovery worker exists.

Account creation has no backend idempotency key. A pending creation is guarded across
navigation, but an uncertain response needs a read-only account refresh; exactly-once
creation across tabs, clients or lost responses cannot be guaranteed.

## Design, accessibility and errors

Shared MUI navy/teal colors, system typography and an 8px spacing scale underpin all
screens. Desktop sidebar starts at 900px; mobile/tablet navigation uses a named modal
with keyboard containment, Escape dismissal and restored trigger focus. Auth introduction
splits at 1200px. Cards, headers, pagination, long identifiers and amounts wrap on phones.
Status chips include text, not color alone. Controls have touch-sized targets, visible
two-tone focus rings, adequate input boundaries and reduced-motion defaults.

Layouts have skip links and named main landmarks; pages update titles and announce/focus
new headings after navigation. Review/edit steps retain meaningful focus. Enabled buttons
apply readable colors immediately, avoiding the disabled-color contrast fade found in
browser tests. A screen boundary inside financial providers preserves original intents
and offers safe recovery navigation without POST/reload. An outer rendering boundary
handles provider failures conservatively; it cannot retain a failed provider subtree.
Async/API failures use safe messages, loading/empty/error states and explicit retry actions.

Rendered axe checks include contrast across Chromium/Firefox/WebKit. Touch emulation and
native Chromium zoom at 200%/400% are covered. **Screen-reader and physical-device checks
remain manual**, as do exhaustive forced-color/hover/visual checks. This is documented
accessibility coverage, not a WCAG certification. See the completion report for evidence.

## Verification commands

Run from `frontend/` unless stated otherwise:

| Command                                                                | Purpose                                                              |
| ---------------------------------------------------------------------- | -------------------------------------------------------------------- |
| `npm ci`                                                               | Install the locked dependency tree; use instead of updating versions |
| `npm run dev`                                                          | Loopback development server and API proxy                            |
| `npm run lint`                                                         | Typed ESLint; zero warnings                                          |
| `npm run typecheck`                                                    | Strict app, test and tool configuration checks                       |
| `npm test` / `npm run test:watch`                                      | Vitest/Testing Library, noninteractive/watch                         |
| `npm run format:check` / `npm run format`                              | Verify/apply Prettier                                                |
| `npm run build` / `npm run preview`                                    | Build / locally preview production assets                            |
| `node scripts/bundle-report.mjs`                                       | Deduplicated JS entry/route graph sizes after build                  |
| `python3 scripts/auth-integration.py`                                  | Real-HTTP API-module suite with disposable PostgreSQL/backend/Vite   |
| `npm run test:fullstack`                                               | Same HTTP suite plus all Playwright projects and SQL reconciliation  |
| `python3 scripts/auth-integration.py --e2e --project=chromium-desktop` | Focused browser run with a fresh disposable stack                    |
| `cd ../backend && ./mvnw test`                                         | Complete backend suite, including PostgreSQL Testcontainers          |

Before the first browser run:

```sh
npx playwright install chromium firefox webkit
npm run test:fullstack
```

Docker, Python 3, Java/Maven and Node are needed. Linux hosts may additionally need the
browser system libraries required by Playwright. The runner packages a temporary backend
source copy, starts a new PostgreSQL 17 container and an independent Vite server/cache,
and cleans up only its own process groups/container. It does not read backend development
environment files or reuse development data/ports. Generated administrator provisioning
and the canonical PENDING fixture occur only inside the disposable database.

Final verification on 2026-12-17: **298 backend, 312 frontend, 5 real-HTTP and 57 browser
checks passed** (672 total). Lint, typecheck, formatting and production build pass.
The disposable database contains 143 payments, 130 balanced journals, 260 entries and
142 matching outbox events, with zero reconciliation mismatches. See the completion
report for scope, browser coverage and limitations.

The internal `test:integration` and `test:e2e` commands require runner-owned fixture
injection; do not point them at development/production data. Browser retries are disabled.
Traces, screenshots, video and persisted auth-state files are not retained, synthetic
passwords/bearer credentials are redacted from browser output, and failure artifacts are
discarded. The real server-expiry check deliberately waits about two minutes for expiry
plus existing skew. These browser tests use Vite development assets; production build is
checked separately, not deployed to an external environment.

## Completion and limitations

[Phase 5 completion report](phase-5-completion.md) records all ten milestones, final
suite counts, accounting reconciliation, bundle measurements and review findings.
Historical evidence: [5.8 accessibility/performance](milestone-5.8-review.md) and
[5.9 full-stack/browser review](milestone-5.9-review.md).

The educational Phase 5 scope is complete; its counts above are historical. Subsequent
Phases 6–8 implement Kafka/fraud assessment, bounded backend recovery, admin review/audit
and customer lifecycle. Cross-tab/reload durable intent recovery, session-management UI,
live push balances, account-status modification, customer/account search
and fees/reversals/reservations remain unimplemented. Deployment/TLS, rate limits/quotas, restricted database runtime roles,
load testing, production Web Vitals and manual assistive-technology verification remain
separate work. Do not treat simulated funding, passing tests or accessibility automation
as production financial-service certification.

## Real asynchronous payment integration

The Phase 7 [isolated lifecycle runner](../../docs/phase-7-integration-review.md) additionally
executes `playwright.async.config.ts` against actual Spring, Kafka and the containerized
verified scorer. Its historical Phase 7 15-case matrix covers pending responses, same-key retry, double-submit
protection, real completion, review-PENDING and durable posting rejection across desktop
and emulated touch browsers, with axe/overflow checks. `e2e-async/` is separate from the
normal synchronous browser suite; its private fixture cannot target arbitrary services.
Run it only through `python3 ai-service/docker/verify-payment-lifecycle.py --browser`
from the repository root. No frontend business behavior or API contract was changed.

## Administrator fraud reviews — Phase 8.5

Protected review queue, investigation and audit routes now consume the existing admin API.
Review approval, execution progress and financial completion are displayed independently.
Mandatory-justification dialogs preserve original decision retries and actor-scoped uncertain
outcomes; no automatic decision POST retries or new backend gates are introduced.
See [UI architecture, routes, recovery and testing](fraud-reviews.md) and the
[backend API contract](../../docs/fraud-review-api.md). Asynchronous admission stays disabled
by default.

## Customer payment status — Phase 8.6

Transfer results, payment history and payment details distinguish processing, under review,
completed and unsuccessful payments using a safe server-derived lifecycle field. Original
financial status stays authoritative. Customer details/results include a progress indicator
and bounded GET refresh (up to 12 automatic attempts, five-second gaps, then manual checks).
Confirmed completion invalidates owner-scoped account and transaction reads; history views
do not clear uncertain-transfer recovery warnings or replace original keys/payloads.
See [API mapping, privacy, refresh limits and testing](../../docs/customer-payment-lifecycle.md).
No financial posting rule or default asynchronous-admission flag changes.

## Phase 8.7 full-stack fraud review verification

From the repository root, run:

```sh
python3 ai-service/docker/verify-payment-lifecycle.py --phase8 --browser
```

This extends the disposable real-model runner with administrator review queues,
investigations, approval/rejection, conflicts, audit history, customer lifecycle refresh
and actor-isolated uncertain-outcome recovery. It also checks real process-crash recovery,
lease fencing, retry exhaustion and financial reconciliation before cleanup. The browser
matrix uses Chromium/Firefox/WebKit desktop and emulated touch phone/tablet, with keyboard,
axe contrast/accessibility and overflow checks. The ordinary `npm run test:fullstack`
synchronous HTTP/browser suite remains separate. These internal browser commands require
the runner's guarded fixtures; never point them at development data.

See the [Phase 8 completion report](../../docs/phase-8-completion.md) and
[integrity review](../../docs/phase-8-integration-review.md) for recorded 8.7 counts, reproduction,
reconciliation evidence and manual accessibility limitations. Documentation finalization
does not rerun those suites.
Default asynchronous admission remains disabled.

## Phase 9.3 backend integration

The backend now rejects unknown JSON fields/duplicate keys and returns safe authentication
errors plus 429/Retry-After. Existing typed requests remain compatible; auth error presentation
already handles 429. Financial mutations retain their original idempotency/recovery rules and
are never automatically retried after rate/error responses. No frontend secret configuration
is introduced. API versus static-host header responsibilities and deployment settings are in
the [9.3 security guide](../../docs/api-security-and-deployment.md).

## Production asset image — Phase 9.4

`Dockerfile` builds the existing typechecked Vite app and serves its static output through
non-root Nginx on 8080, with same-origin `/api` proxying, SPA fallback, cache/security headers
and a health probe. Node and tests stay in the build stage. The optional isolated local stack
publishes loopback 8081 and retains CSRF/HttpOnly cookie/session behavior. See the [container
and CI guide](../../docs/containers-and-ci.md) for role/secrets setup, transport limits and GHCR tags.
