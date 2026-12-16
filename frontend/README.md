# SecurePay frontend — Phase 5, Milestone 5.9

React/TypeScript/Vite application with a navy banking design system, responsive
layouts, functional registration/login, and role-protected customer/admin workspaces.
The customer dashboard, account listing, account details and creation dialog use real
account APIs. A three-step money transfer workflow supports confirmed intents, payment
results and safe idempotent recovery. Paginated payment history/details and account-level
completed transaction history are implemented. Administrators have a real access dashboard,
a simulated funding workflow and payment inspection. Funding creates simulated ledger money only.
The backend, migrations and Docker configuration are unchanged.

## Setup and commands

Use Node 24.21.0 (`nvm use`, see `.nvmrc`) and npm. The package engine range also permits
compatible Node 22.22.2+, Node 24.15+ within their majors, and Node 26+; checks here ran
on Node 24.21.0 / npm 11.19.0. The jsdom test runtime determines the lower supported
patch versions. `package-lock.json` records the installed dependency tree.

```sh
cd frontend
npm ci
# Optional: defaults work without a local environment file.
cp .env.example .env
npm run dev
```

| Command                | Purpose                                                       |
| ---------------------- | ------------------------------------------------------------- |
| `npm run dev`          | Loopback Vite dev server, port 5173                           |
| `npm run lint`         | Type-aware ESLint, React Hooks/Refresh checks, zero warnings  |
| `npm run typecheck`    | Strict TypeScript checks for app/tests and Vite config        |
| `npm test`             | Vitest + React Testing Library, noninteractive                |
| `npm run test:watch`   | Interactive test watch mode                                   |
| `npm run build`        | Type check and generate production `dist/`                    |
| `npm run preview`      | Preview `dist/` locally on port 4173; not a production server |
| `npm run format`       | Apply Prettier                                                |
| `npm run format:check` | Verify formatting                                             |

## Environment and API configuration

`VITE_API_BASE_URL` defaults to `/api`. During development Vite proxies `/api` to
`BACKEND_PROXY_TARGET`, default `http://127.0.0.1:8080`, preserving backend API paths.
This supports same-origin browser requests without changing backend CORS or Docker.
Authenticated customer and administrator pages fetch only their supported backend resources.

An absolute HTTP(S) API base such as `https://api.example.test/api` is also supported.
Cross-origin deployments must configure allowed origins on the backend separately.
Production hosting must route `/api` to the backend or build with an appropriate
absolute base URL; Vite's development proxy is not a production reverse proxy.

Zod validates configuration at Vite dev/build startup and browser initialization.
Blank values, unsupported protocols, protocol-relative URLs, credentials, query strings,
and fragments are rejected. Root-relative paths and trailing-slash normalization are
supported. Restart Vite after changing environment values. `VITE_*` values are public
and embedded in the build: never store credentials, tokens, or secrets in them.
`BACKEND_PROXY_TARGET` is a development server setting, not a browser environment key.
Only `.env.example` is committed; local environment files are ignored.

Axios uses the validated base URL and a 10-second timeout. Public registration/login
requests use a separate client. Authenticated requests attach an in-memory bearer token;
absolute request targets and changes to the configured base URL are rejected. Use `/api`
with the Vite proxy locally; production should provide a same-origin `/api` reverse proxy.
An absolute cross-origin API URL requires backend CORS configuration, which this milestone
does not change.

## Folder structure

```text
src/
  api/          # Transport, auth/account API contracts and session interceptors
  assets/       # Local SVG branding
  components/   # Branding, navigation, headers, status/loading/empty/error states
  config/       # Validated environment and QueryClient factory
  context/      # Theme, QueryClient and Auth providers
  hooks/        # Auth, account queries/mutations, RHF/Zod and page-title hooks
  layouts/      # Auth, customer, admin and shared responsive workspace shell
  pages/        # Authentication, customer/admin dashboards, accounts, transfers, histories and funding
  routes/       # Lazy route tree and authentication/role guard
  schemas/      # Environment/authentication/account schemas and regression tests
  theme/        # Material UI theme and system typography
  types/        # Strict Vite environment type declarations
  utils/        # Safe error translation and exact monetary arithmetic
  test/         # Testing Library cleanup and deterministic viewport helper
  App.tsx
  App.test.tsx
  main.tsx
```

Use the `@/` alias for imports from `src/`. Material UI uses Emotion and a shared theme;
Material Icons are imported by individual module. Layouts and pages load lazily with an
accessible loading fallback. Browser routing requires a production host SPA fallback to
index.html. No external font or image service is needed.

`useZodForm` connects React Hook Form to `zodResolver`, supports distinct typed input /
parsed output, and defaults validation to blur/revalidation on change. It is infrastructure
used by authentication and financial forms.

## Quality configuration and verification

TypeScript uses `strict`, `noUncheckedIndexedAccess`, `exactOptionalPropertyTypes`,
unused-symbol checks, and related strict options. ESLint uses typed TypeScript rules
and React Hooks/Refresh rules; eslint-config-prettier prevents conflicting style rules.
Prettier handles formatting separately.

The current Vite template defaults to TypeScript 7 and Oxlint. This project intentionally
uses TypeScript 6.0 because the installed typescript-eslint supports TypeScript <6.1,
and replaces Oxlint with the requested ESLint setup. No compatibility peer overrides
or suppressed type errors were needed.

Vitest runs in jsdom with jest-dom matchers, explicit cleanup, and mock resets. The
312 unit/component/accessibility tests cover exact monetary parsing/formatting, account API contracts,
account creation/invalidation, ownership errors, responsive account pages, and authentication contracts, safe errors, login/registration,
profile verification, guest/role guards, intended destinations, pending submission,
logout/cache cleanup, expiration, overlapping sessions and stale response isolation,
plus existing responsive navigation, shared states and environment validation.
Transfer validation, exact serialization, review/confirmation, concurrent submissions,
uncertain recovery, session isolation and cache invalidation are also covered.
The normal suite mocks network calls. Five real HTTP tests use the frontend API
modules against the actual backend through the Vite proxy and disposable PostgreSQL.
Run lint, typecheck, test, build and format:check before committing. Generated dist,
node_modules, coverage, logs and TypeScript build metadata are not committed.

## Design system and routes

The theme uses dark navy navigation, a light content canvas, teal accents, semantic
status colors, system typography and an 8px spacing scale. Component defaults provide
consistent buttons, cards, chips, alerts and form outlines. Interactive elements have
visible focus styles; buttons/icon buttons have at least 44px touch targets. Reduced
motion preferences are respected. Status chips include readable labels, not just color.
Workspace headers display a functional profile/sign-out menu instead of Preview status.

| Route                 | Layout / placeholder                                          |
| --------------------- | ------------------------------------------------------------- |
| `/`                   | Redirect to `/dashboard`                                      |
| `/dashboard`          | Customer dashboard                                            |
| `/accounts/:id`       | Customer account details                                      |
| `/accounts`           | Customer accounts                                             |
| `/transfers`          | Customer transfers                                            |
| `/payments/:id`       | Customer payment details                                      |
| `/payments`           | Paginated customer payment lifecycle history                  |
| `/admin`              | Redirect to `/admin/dashboard`                                |
| `/admin/dashboard`    | Admin dashboard                                               |
| `/admin/payments/:id` | Administrator payment details                                 |
| `/admin/funding`      | Simulated EUR funding workflow                                |
| `/auth`               | Redirect to `/auth/login`                                     |
| `/auth/login`         | Sign-in form                                                  |
| `/auth/register`      | Registration form                                             |
| `/login`, `/register` | Aliases redirecting to canonical auth routes                  |
| Unknown routes        | Not-found page within the matching customer/admin/auth layout |

Desktop workspaces have a persistent sidebar at the MUI `md` breakpoint (900px).
Smaller screens have a temporary drawer with labeled open/close controls, Escape /
backdrop dismissal, focus trapping and focus restoration. Choosing a navigation link
closes the drawer. Mobile navigation state is discarded when switching to the desktop
layout, avoiding an unexpected open drawer after a breakpoint change. Authentication
pages use a split introduction/content layout at `lg` (1200px) and a compact layout
below that breakpoint.

All layouts expose a main landmark and skip link; pages have one level-one heading
and update the document title. Navigation links use React Router's `aria-current`
state. Headers, branding, navigation and loading/empty/error/status components are
reusable. Error retry actions are supplied through callbacks; authentication errors and loading
states support authentication/account requests. Dashboard totals and empty states
come from successful backend responses; loading/error states never substitute zero balances.

## Authentication lifecycle and security decisions

- Registration sends only firstName, lastName, email and password; it creates a CUSTOMER
  and returns a user DTO, without a token. The success state asks the user to sign in.
- Login sends only email/password, validates the response, then calls `GET /api/users/me`.
  The active profile and login identity/role must agree before entering a workspace.
- RHF/Zod enforce required fields, 100-character names, 254-character email, registration
  passwords of 12–72 characters and at most 72 UTF-8 bytes. Login permits older short
  passwords. Passwords are never trimmed. Backend validation remains authoritative.
- JWTs live only in a provider ref. No localStorage, sessionStorage, cookie, URL, query
  cache or Axios default stores the token. Reloading or opening another tab requires login.
- Expiration uses the earlier of JWT `exp` and `expiresIn`, checked each second, on focus /
  visibility changes, and before API requests. Decoding `exp` is only a scheduling aid;
  the backend verifies the signature and current user eligibility. API 401 expires the
  matching session; 403 does not log the user out. There is no refresh-token endpoint.
- Logout aborts pending login/profile requests, cancels queries and clears the query and
  mutation caches. Session revisions reject stale responses, including identical JWTs
  issued during successive logins in the same second. Interceptors are ejected on unmount.
- Guests go to `/auth/login`. CUSTOMER and ADMIN workspaces require their corresponding
  role; cross-role navigation redirects to the user's own dashboard. Login return paths
  use a role-specific allowlist, preventing external or cross-role redirects.
- Profile menu displays the authenticated name, email and role and supports sign-out.
  Error messages are static/safe; backend field-error keys are allowlisted and raw server
  messages, Axios diagnostics, passwords and tokens are never rendered or logged.

### Isolated backend integration

Run `python3 scripts/auth-integration.py` from frontend. Requires Docker, Java 21,
Maven wrapper dependencies and the installed Node packages. The runner builds the
unchanged backend, starts a new `postgres:17` container with generated credentials and
an empty database, launches backend/Vite on loopback ports, and runs `npm run test:integration`.
It verifies registration, duplicate-email rejection, invalid credentials, login, `/me`,
customer/admin API isolation, invalid JWT expiration and logout through frontend API
modules. It also verifies empty account lists, creation, retrieval, query invalidation,
unique account numbers, zero balances and ownership isolation between two customers.
For transfer fixtures only, it registers an administrator and two customers in the empty
database, promotes only the fixture administrator using isolated SQL, and seeds 100 EUR
through the existing backend funding endpoint. The administrator UI uses that same endpoint.
The transfer test submits concurrent duplicates, verifies completed/rejected replays and
409 conflicts, and checks sender/recipient balances of 87.66 / 12.34 EUR. SQL verification
checks seven customer ledger accounts, four balanced journals, eight entries, six terminal
payments/outbox events and zero account-ledger reconciliation mismatches. It also seeds
one correctly fingerprinted PENDING payment directly into the disposable database for
read-only history testing. The pending intent is never executed: SQL verifies it has no
journal or outbox event. A separate funding customer has an ACTIVE and a FROZEN account.
Funding tests credit 25.67 EUR once under concurrent duplicates, reject funding to the frozen
account, and recover a seeded PENDING funding intent with its original key for another 0.01 EUR.
The funded balance is 25.68 EUR and the frozen balance remains zero. Customers receive 403
from administrator status, funding and payment detail endpoints. History checks cover four
lifecycle records for the transfer fixtures, server pagination,
sender/recipient visibility, credit/debit direction, and exclusion of pending/rejected
requests from completed ledger transactions.
The runner preserves an existing Vite server by launching a separate random-port proxy
with `--bypass-lock`, then removes only its own container/process groups in `finally`.
Fixture tokens are passed only to Node integration tests through a non-VITE environment
variable and Vitest provide/inject; they are never embedded in the browser build.
`npm run test:integration` requires this runner's fixture environment.
Do not run the integration test directly against a development or production API.
Credentials and server logs are kept out of test output; temporary logs are deleted.
The script does not read repository `.env` files for the backend or reuse development data.

### Remaining limitations

Client route guards improve navigation; the backend remains the authorization boundary.
No refresh tokens, cross-tab logout, server-side JWT revocation, password reset or background
profile polling are available. An inactive user is rejected by the backend on the next
request; idle client profile data is not continuously refreshed. In-memory sessions are
intentionally lost on reload. The automated accessibility audit covers all main routes at
320, 768 and 1440 CSS-pixel breakpoints; jsdom does not measure rendered reflow. Native
Chrome sign-in was visually checked at 320 CSS pixels. Milestone 5.9 adds authenticated Chromium/Firefox/WebKit, touch-emulation and native
Chromium zoom coverage; physical-device and assistive-technology checks remain manual. See the [Milestone 5.8 review](docs/milestone-5.8-review.md)
for exact coverage, findings and before/after bundle measurements. The production entry
is now approximately 489.4 kB (155.17 kB gzip as reported by Vite), without a chunk-size advisory.
No Kafka, fraud detection or backend changes are included. Milestones 5.6, 5.7 and 5.8 are finalized as related commits on `feature/frontend`.

## Administrator dashboard and simulated funding

Backend contracts were inspected first: `AdminController`, `AdminPaymentController`,
`FundingPaymentRequest`, `FundingRequest`, `SimulatedFundingService`, `FundingAuthorization`,
`PaymentResponse`, `PaymentApiSupport`, security configuration and payment API documentation.

| Frontend              | Backend API                        | Behavior                                                                                 |
| --------------------- | ---------------------------------- | ---------------------------------------------------------------------------------------- |
| `/admin/dashboard`    | `GET /api/admin/status`            | Display authenticated administrator identity and the real access-check result            |
| `/admin/funding`      | `POST /api/admin/payments/funding` | Validate customer account UUID/amount, review, confirm, then present the funding outcome |
| `/admin/payments/:id` | `GET /api/admin/payments/{id}`     | Inspect a known payment UUID; administrators may inspect funding or transfer payments    |

- The status response is exactly `status: UP` and `message: Administrator access granted`.
  It confirms endpoint access; it does not supply platform-wide health, user/account counts,
  transaction totals or balances. The dashboard displays no fabricated statistics. A known
  payment ID can be entered for inspection; no unsupported customer/account/payment search
  or listing endpoint is invented.
- Funding is prominently labeled simulated money in details, review, result and dashboard
  guidance. It creates test EUR ledger money, not a real deposit or external bank payment.
  Destination UUID validation is local; account existence, active customer ownership,
  account status and balance overflow remain backend-authoritative because no administrator
  customer/account lookup API exists. No frontend destination balance is fabricated.
- Amount input reuses transfer monetary rules: positive EUR, at most 17 integer digits and
  two decimal places. Review and serialization use bigint cents; raw response JSON is parsed
  losslessly. The request contains only destinationAccountId and numeric amount, never an
  actor/role field. The JWT exclusively determines the administrator.
- `usePaymentIntent` extracts the existing tested transfer idempotency/recovery engine for
  both flows. Customer transfers and administrator funding have separate providers, contexts,
  role checks, markers, payment keys, payload matchers and cache namespaces. This shares the
  behavior without sharing financial intents between actors or payment types.
- Each confirmed funding intent freezes its original payload and generates one Web Crypto
  UUID key. Duplicate clicks and concurrent retries are guarded synchronously. POST retry
  remains disabled. Manual retry keeps the original key/payload; a known payment is read
  first and terminal results stop further posting. Pending, rejected, conflicting,
  unauthorized and uncertain results use safe explicit messages.
- Dispatch rechecks the original actor/role, including after a pending status read. Review
  reproduced a request-interceptor race where a queued request could attach a later session's
  token. Credentials now bind synchronously to the originating session, with rejection handlers
  that stop dispatch; response revision checks still reject late responses. A regression fails
  on the old behavior and passes with this fix. See [Axios synchronous interceptors](https://github.com/axios/axios/blob/v1.x/docs/pages/advanced/interceptors.md).
- Funding GET/cache keys use `admin-payments` plus the administrator ID, separate from customer
  payment history. Outcomes invalidate only that administrator's payment cache. Customer
  accounts in another browser/session refresh through their normal account/history queries;
  administrator funding does not fetch unauthorized customer endpoints or fabricate a new balance.
- Unresolved intent metadata stays in memory across navigation and same-administrator re-login.
  Other users cannot see or replay it. Only a boolean `securepay.funding.unresolved` marker is
  stored in session storage, separate from the transfer marker; tokens, keys, payloads and
  financial details are not persisted. Reloading loses recovery metadata and blocks replacement
  funding in that tab pending independent verification. Storage/unload warnings are best effort;
  there is no exactly-once guarantee across lost state, new tabs or separate clients.
- Viewing an administrator payment detail never clears an unresolved funding warning. An explicit
  original-intent status check is required. There is no automatic polling, recovery worker, new
  key after uncertainty, or one-click reset of blocked/conflicting funding. Unknown outcomes and
  invalid/unavailable destinations may require independent administrator verification.
- Frontend ADMIN guards protect administrator routes, including validated payment-detail login
  returns; backend JWT/current-user eligibility remains the security boundary. Inputs, keyboard
  step focus, mobile layouts, loading/errors and safe payment components reuse the design system.

## Milestone 5.7 changed files

| Files                                                                                                                                                                 | Responsibility                                                                                 |
| --------------------------------------------------------------------------------------------------------------------------------------------------------------------- | ---------------------------------------------------------------------------------------------- |
| `src/api/admin.ts`, `src/schemas/funding.ts`, `src/config/admin-keys.ts`, `src/hooks/useAdmin.ts`                                                                     | Supported administrator endpoints, exact funding validation and isolated read caches           |
| `src/api/payment-transport.ts`, `src/api/payments.ts`                                                                                                                 | Shared lossless payment/replay/Location handling for customer and administrator APIs           |
| `src/types/payment-intent.ts`, `src/hooks/usePaymentIntent.ts`, `src/context/TransferProvider.tsx`, `src/context/transfer-context.ts`                                 | Shared actor-scoped idempotency engine while preserving the transfer contract                  |
| `src/context/FundingProvider.tsx`, `src/context/funding-context.ts`, `src/hooks/useFunding.ts`, `src/utils/funding-errors.ts`                                         | Administrator-only funding state, recovery and safe errors                                     |
| `src/components/AdminRequestError.tsx`, `src/components/FundingRecoveryNotice.tsx`                                                                                    | Safe administrator errors and recovery guidance                                                |
| `src/pages/AdminDashboardPage.tsx`, `src/pages/FundingPage.tsx`, `src/pages/AdminPaymentDetailsPage.tsx`                                                              | Functional administrator access dashboard, three-step simulated funding and payment inspection |
| `src/context/AppProviders.tsx`, `src/routes/AppRoutes.tsx`, `src/pages/AuthPage.tsx`, deleted `src/pages/WorkspacePage.tsx`                                           | Provider/route integration, safe login returns and removal of the final placeholders           |
| `src/api/session.ts`, `src/api/session.test.ts`, `src/utils/transfer-errors.ts`                                                                                       | Original-session credential binding regression/fix and generic payment rejection copy          |
| `src/api/admin.test.ts`, `src/context/FundingProvider.test.tsx`, `src/pages/Admin.test.tsx`, `src/test/funding.ts`, `src/App.test.tsx`, `src/pages/AuthPage.test.tsx` | Validation, roles, precision, replay, recovery, isolation, cache and UI regressions            |
| `src/integration/funding-fixture.ts`, `src/integration/funding.integration.ts`, `vitest.integration.config.ts`, `scripts/auth-integration.py`                         | Real funding, seeded pending recovery, customer rejection and database reconciliation          |
| `README.md`                                                                                                                                                           | Contracts, design decisions, test results and limitations                                      |

## Payment and transaction history

Backend contracts were inspected before implementation: `PaymentResponse`, `TransactionResponse`,
`PageResponse`, `PaymentQueryService`, payment/transaction controllers, ledger-entry queries,
`TransactionMapper`, and the payment API documentation. The interface preserves this distinction:

| View                                | Records shown                                                                                          |
| ----------------------------------- | ------------------------------------------------------------------------------------------------------ |
| `/payments`                         | Payment lifecycle requests: COMPLETED, PENDING and REJECTED, including inbound simulated funding       |
| `/payments/:id`                     | One currently visible payment, its account UUIDs, amount, status, timestamps and safe rejection reason |
| `/accounts/:id` transaction section | Completed customer ledger postings only; DEBIT is outgoing and CREDIT is incoming                      |

- APIs are `GET /api/payments`, `GET /api/payments/{id}` and
  `GET /api/accounts/{id}/transactions`. Actor identity remains exclusively in the JWT.
  Customer payment visibility covers current ownership of either referenced account.
  Missing and non-owned resources share the same unavailable handling.
- The general payment schema supports TRANSFER and SIMULATED_FUNDING. Funding has a null
  source account ID. Transfer submission/recovery still explicitly requires a TRANSFER
  response matching the original accounts and exact amount. Pending/rejected payments do
  not imply money movement; rejected responses retain null completedAt.
- History uses the existing raw/lossless JSON parsing approach. All money stays in bigint
  cents; transaction amounts are positive values with separate readable incoming/outgoing
  direction and a display sign. Amounts are not running balance snapshots. Page totals are
  bigint too; bounded page indexes/sizes are safely represented as numbers.
- Backend pagination is zero-based, defaults to 20 rows, and permits 1–100 rows. UI options
  are 10, 20, 50 and 100. Only page/size parameters are sent. Ordering is fixed by the backend
  to createdAt DESC, id DESC; no unsupported status/type/account/date filters are invented.
  Metadata and requested page/size must agree. Changing size resets to page zero. First,
  previous and next controls respect backend offset limits. Empty out-of-range pages offer
  navigation back rather than claiming that no payments ever existed.
- History queries include customer ID, resource/account ID and pagination parameters.
  No previous page/customer data is shown as a placeholder during a new request. Query
  cancellation, bounded safe read retries, focus refresh and explicit refresh are supported.
  Loading/error states never invent records, amounts, statuses or empty financial histories.
- Payment cards/details expose DTO-provided UUIDs, not invented counterparty account numbers
  or owner identities. Unknown rejection codes receive a generic safe explanation. Internal
  credentials, idempotency keys, journal metadata and raw server diagnostics are not rendered.
- Transfer outcomes invalidate owner-scoped account, payment and transaction queries, including
  uncertain outcomes where a commit may already have succeeded. Transfer status checks and
  payment details share the same owner-scoped payment detail key.
- Transfer results link to payment details/history. Recovery notices explain how to compare
  the exact payment ID, accounts, amount and creation time. Merely viewing a similar record,
  opening completed details, or seeing an empty page never clears the transfer intent or its
  reload warning marker. An explicit original-intent status check remains necessary; lost
  intent metadata still requires independent verification rather than a replacement payment.

Offset pages do not form a shared snapshot, so concurrent inserts may shift boundaries.
Pagination state is local to the view and resets when the view is remounted. There is no
server-side filtering, automatic pending-payment polling, background recovery or marker-clear
shortcut. Device-local timestamps are shown with full ISO datetime values on time elements.
Real browser/assistive-technology review remains manual; responsive behavior is tested in jsdom.

## Milestone 5.6 changed files

| Files                                                                                                                                                                                                     | Responsibility                                                                                        |
| --------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- | ----------------------------------------------------------------------------------------------------- |
| `src/api/payments.ts`, `src/api/transactions.ts`, `src/schemas/payment.ts`, `src/schemas/transaction.ts`, `src/schemas/page.ts`                                                                           | General payment/funding contracts, exact transaction parsing and validated server pagination          |
| `src/config/history-keys.ts`, `src/hooks/useHistory.ts`, `src/utils/payment-labels.ts`                                                                                                                    | Owner-scoped query keys, history hooks and readable type labels                                       |
| `src/components/HistoryPagination.tsx`, `src/components/HistoryError.tsx`, `src/components/PaymentSummary.tsx`, `src/components/PaymentRecoveryNotice.tsx`, `src/components/AccountTransactions.tsx`      | Reusable pagination, safe errors, lifecycle display, recovery guidance and account ledger history     |
| `src/pages/PaymentHistoryPage.tsx`, `src/pages/PaymentDetailsPage.tsx`, `src/pages/AccountDetailsPage.tsx`                                                                                                | Payment pages and embedded transaction history                                                        |
| `src/routes/AppRoutes.tsx`, `src/pages/AuthPage.tsx`, `src/components/WorkspaceNavigation.tsx`, `src/pages/WorkspacePage.tsx`                                                                             | Protected detail routes, safe login return, active navigation and removal of the payment placeholder  |
| `src/context/TransferProvider.tsx`, `src/pages/TransferPage.tsx`                                                                                                                                          | Shared payment detail caching, history invalidation and recovery navigation                           |
| `src/api/history.test.ts`, `src/pages/History.test.tsx`, `src/test/history.ts`, `src/context/TransferProvider.test.tsx`, `src/App.test.tsx`, `src/pages/Accounts.test.tsx`, `src/pages/AuthPage.test.tsx` | Contract, precision, pagination, ownership, invalidation, navigation and compatibility regressions    |
| `src/integration/transfer-fixture.ts`, `src/integration/transfers.integration.ts`, `vitest.integration.config.ts`, `scripts/auth-integration.py`                                                          | Real completed/pending/rejected history, ledger-only transaction reads and fixture consistency checks |
| `README.md`                                                                                                                                                                                               | Feature contracts, design decisions, tests and remaining limitations                                  |

## Money transfers: workflow and recovery

Backend contracts were inspected before implementation: `TransferPaymentRequest`,
`TransferRequest`, `PaymentResponse`, `PaymentController`, `PaymentApiSupport`, acceptance /
posting services, global errors, and `backend/docs/payment-api.md`. The workflow is:

1. **Details:** choose an owned ACTIVE source account, enter a distinct recipient account
   UUID and positive EUR amount with at most 17 integer digits and two fractional digits.
   There is no backend recipient lookup endpoint. The recipient's 20-digit account number
   cannot be used; the UI explains that UUID existence/eligibility is checked on submission.
   Current source balance checks are advisory; the backend remains authoritative.
2. **Review and confirm:** show the exact source, recipient and EUR amount. Editing remains
   possible before confirmation. Confirmation freezes a canonical payload and generates one
   Web Crypto `crypto.randomUUID()` idempotency key (requires HTTPS or secure localhost).
3. **Payment result:** display COMPLETED, PENDING or durable REJECTED results. Backend
   failure codes map to safe messages, including insufficient funds and overflow. A new
   REJECTED payment is still an accepted HTTP 201; the status in the DTO determines outcome.

`POST /api/payments/transfers` sends only sourceAccountId, destinationAccountId and amount,
with the original `Idempotency-Key`. The amount is emitted as an exact JSON numeric literal
from bigint cents, never a JS number. Responses and `GET /api/payments/{id}` are parsed with
lossless-json and Zod. Payment identity, type, account IDs, amount, currency, terminal-state
fields and replay metadata must agree with the confirmed intent. REJECTED responses have
a failure code and null completedAt, matching the backend DTO/database contract.

- A single in-memory intent per customer survives route changes and logout/re-login in the
  same application instance. Different customers cannot see or replay it. Intent metadata
  is retained specifically for recovery; JWTs remain memory-only and logout clears private
  query/mutation caches as before. No key/payload/token is persisted in browser storage.
- Synchronous intent/key guards and per-key in-flight locks prevent duplicate submissions.
  POST mutations have retry disabled. A network error or 503 never creates a new key and
  never automatically resubmits. Account queries are invalidated after outcomes, including
  uncertain outcomes where posting may already have committed.
- A valid payment Location on 503 is reduced to an ID, never followed as an arbitrary URL.
  The first known payment ID is retained. **Check payment status** performs a read-only GET.
  **Retry original transfer** first checks a known payment; terminal results stop there,
  PENDING permits the identical POST/key, and failed GETs stop without posting. If no ID
  was received, explicit retry resends only the identical POST/key.
- 409 conflicts, authorization and validation failures preserve the intent and block a
  replacement request. They never silently generate a new key. Unknown/blocked outcomes
  require verification rather than a potentially duplicate payment. This conservative flow
  also means a syntactically valid but unavailable recipient may require administrator
  verification; no server-assisted intent lookup by key or repair endpoint exists.
- New transfer creation requires a verified terminal result and an explicit **Start a new
  transfer** action. Pending/uncertain/blocked/conflicting intents cannot be edited or replaced.
- Unresolved transfers register a beforeunload warning. Session storage keeps only a boolean
  `securepay.transfer.unresolved` marker. Reloading loses the actual key/payload; the marker
  blocks creation in that tab and tells the user to verify the previous payment with an
  administrator. It cannot reconstruct or automatically recover a lost intent. Browser
  storage/unload warnings are best effort; closing a tab, unavailable storage, a new tab or
  another device cannot be protected by this client-only mechanism. No exactly-once claim
  is made across lost client state. There is deliberately no one-click bypass of the warning.
- No automatic payment polling or recovery worker is added. Recovery actions are explicit.
  Layouts are responsive, inputs use decimal keyboard hints and visible errors, and review /
  result headings receive keyboard focus when advancing steps. Real device and assistive
  technology verification remains manual.

## Milestone 5.5 changed files

| Files                                                                                                                                                          | Responsibility                                                                        |
| -------------------------------------------------------------------------------------------------------------------------------------------------------------- | ------------------------------------------------------------------------------------- |
| `src/api/payments.ts`, `src/schemas/payment.ts`, `src/schemas/transfer.ts`                                                                                     | Exact payment transport, DTO/lifecycle validation and transfer input rules            |
| `src/utils/money.ts`, `src/utils/transfer-errors.ts`                                                                                                           | Canonical decimal serialization and safe result/error messages                        |
| `src/context/transfer-context.ts`, `src/context/TransferProvider.tsx`, `src/hooks/useTransfer.ts`                                                              | Stable customer-scoped intents, keys, single-flight recovery and account invalidation |
| `src/pages/TransferPage.tsx`                                                                                                                                   | Details, review/confirmation and result interface                                     |
| `src/context/AppProviders.tsx`, `src/routes/AppRoutes.tsx`, `src/pages/WorkspacePage.tsx`                                                                      | Provider/route integration and removal of the transfer placeholder                    |
| `src/test/payments.ts`, `src/schemas/transfer.test.ts`, `src/api/payments.test.ts`, `src/context/TransferProvider.test.tsx`, `src/pages/TransferPage.test.tsx` | Fixtures plus validation, monetary, API, lifecycle, concurrency and UI regressions    |
| `src/integration/transfer-fixture.ts`, `src/integration/transfers.integration.ts`, `vitest.integration.config.ts`, `scripts/auth-integration.py`               | Isolated funded fixtures, real transfers/replays and database reconciliation          |
| `README.md`                                                                                                                                                    | Workflow, recovery policy, tests and remaining limitations                            |

## Customer accounts: contracts and design

Backend contracts were inspected before implementation: `AccountResponse`, `AccountController`,
`AccountService`, `AccountStatus`, `AccountNumberGenerator` and Flyway V2. Responses contain
id, accountNumber, currency, balance, status, createdAt and updatedAt. Ownership comes from
the JWT; the frontend never supplies an owner identifier.

| Request                  | Behavior                                                           |
| ------------------------ | ------------------------------------------------------------------ |
| `GET /api/accounts`      | Fetch the authenticated customer's accounts                        |
| `POST /api/accounts`     | No body; creates an ACTIVE EUR account with zero balance           |
| `GET /api/accounts/{id}` | Fetch an owned account; missing/non-owned accounts both return 404 |

- `/dashboard` shows the authenticated customer's name/email, account count, exact total
  balance and account cards. The total includes ACTIVE, FROZEN and CLOSED accounts and is
  explicitly labeled as covering all statuses; it is not an available-to-spend balance.
- `/accounts` lists real account numbers, balances, currencies and readable status chips.
  `/accounts/:id` displays the balance, status and timestamps. Invalid UUIDs are rejected
  locally; missing/non-owned IDs share one safe unavailable message. The Accounts menu
  stays active for details, and login can return to a validated account-details path.
- Account requests use authenticated Axios with its response parser bypassed. The raw
  response is parsed using [lossless-json](https://github.com/josdejong/lossless-json),
  validated with Zod, and converted directly into `bigint` cents. Native JSON parsing,
  `Number`, floating-point addition and `toFixed` never handle monetary values. The maximum
  supported individual balance is 99,999,999,999,999,999.99 EUR (`NUMERIC(19,2)`). Aggregate
  totals can exceed that maximum without rounding. Unexpected precision/ranges/currencies
  fail validation rather than displaying rounded data. Account numbers remain 20-digit strings.
- `Intl.NumberFormat` formats the integer portion as a bigint; the exact two-digit cent
  portion is inserted separately. EUR display uses en-IE grouping and two decimal places.
  Query data is memory-only; serializing these bigint values would require a custom serializer.
- Query keys include the authenticated user ID. Read requests consume query cancellation
  signals, refetch on mount/focus, and use at most one retry for network/server errors.
  Authorization, ownership and malformed-response errors are not automatically retried.
- Successful creation caches the detail and invalidates account queries, following
  [TanStack Query mutation invalidation](https://tanstack.com/query/latest/docs/framework/react/guides/invalidations-from-mutations).
  The dashboard and list share the same owner-scoped list query.
- Confirmation is required; duplicate clicks are guarded synchronously and submission stays
  disabled during the mutation/refetch. A pending creation also disables creation after
  navigation between dashboard and accounts. Account creation is never automatically retried.
- The backend account-creation endpoint has no idempotency key. A timeout may happen after
  creation commits, so the dialog warns that the outcome is uncertain and offers a read-only
  refresh instead of resubmission. Client guards cannot guarantee exactly-once creation
  across lost responses, multiple tabs or separate clients. No backend changes were made.
- Account listing is unpaginated because the existing backend endpoint is unpaginated.
  There is no live balance subscription or background polling; mount/focus/invalidation
  refreshes data. Real browser/device and assistive-technology review remains manual.

## Milestone 5.4 changed files

| Files                                                                                                                         | Responsibility                                                                                    |
| ----------------------------------------------------------------------------------------------------------------------------- | ------------------------------------------------------------------------------------------------- |
| `src/api/accounts.ts`, `src/schemas/account.ts`                                                                               | Lossless API parsing, account validation and DTO types                                            |
| `src/utils/money.ts`, `src/utils/account-errors.ts`                                                                           | Exact cent arithmetic/formatting and safe account errors/retry rules                              |
| `src/hooks/useAccounts.ts`                                                                                                    | Owner-scoped queries, cancellation, creation mutation and invalidation                            |
| `src/components/AccountCards.tsx`, `src/components/AccountError.tsx`, `src/components/CreateAccountDialog.tsx`                | Responsive account display, errors and guarded creation flow                                      |
| `src/pages/DashboardPage.tsx`, `src/pages/AccountsPage.tsx`, `src/pages/AccountDetailsPage.tsx`                               | Functional customer dashboard, account listing and details                                        |
| `src/routes/AppRoutes.tsx`, `src/pages/AuthPage.tsx`, `src/components/WorkspaceNavigation.tsx`, `src/pages/WorkspacePage.tsx` | Account route wiring, safe login return, active navigation and removal of superseded placeholders |
| `src/api/accounts.test.ts`, `src/utils/money.test.ts`, `src/pages/Accounts.test.tsx`, `src/test/accounts.ts`                  | API, precision, component and lifecycle coverage with deterministic fixtures                      |
| `src/App.test.tsx`, `src/pages/AuthPage.test.tsx`                                                                             | Preserve existing layout/authentication coverage with account API mocks                           |
| `src/integration/accounts.integration.ts`, `scripts/auth-integration.py`                                                      | Real account lifecycle, two-customer isolation and database/ledger verification                   |
| `package.json`, `package-lock.json`, `README.md`                                                                              | lossless-json 4.3.4 and milestone documentation                                                   |

## Milestone 5.3 changed files

| Files                                                                                                                                         | Responsibility                                                                              |
| --------------------------------------------------------------------------------------------------------------------------------------------- | ------------------------------------------------------------------------------------------- |
| `src/api/auth.ts`, `src/api/client.ts`, `src/api/session.ts`                                                                                  | Public auth/profile APIs, authenticated transport, session isolation and expiration parsing |
| `src/schemas/auth.ts`, `src/utils/auth-errors.ts`                                                                                             | Request/response contracts and safe validation/error messages                               |
| `src/context/auth-context.ts`, `src/context/AuthProvider.tsx`, `src/context/AppProviders.tsx`, `src/hooks/useAuth.ts`                         | In-memory session state, profile verification, lifecycle and provider wiring                |
| `src/pages/AuthPage.tsx`, `src/components/UserMenu.tsx`                                                                                       | Functional forms, profile display and logout                                                |
| `src/routes/RequireAuth.tsx`, `src/routes/AppRoutes.tsx`                                                                                      | Authentication, role restrictions and nested routing                                        |
| `src/layouts/AuthLayout.tsx`, `src/layouts/WorkspaceLayout.tsx`, `src/components/WorkspaceNavigation.tsx`                                     | Replace public preview labels and controls with authenticated workspace navigation          |
| `src/App.test.tsx`, `src/api/session.test.ts`, `src/context/AuthProvider.test.tsx`, `src/pages/AuthPage.test.tsx`, `src/schemas/auth.test.ts` | Layout compatibility, transport, session, form and authorization regressions                |
| `src/integration/auth.integration.ts`, `scripts/auth-integration.py`, `vitest.integration.config.ts`                                          | Real API contract test and disposable PostgreSQL/backend/Vite runner                        |
| `package.json`, `vite.config.ts`, `tsconfig.node.json`, `README.md`                                                                           | Integration command, test separation, strict config checks and documentation                |

## Installed versions (2026-12-16)

| Package                       | Installed version |
| ----------------------------- | ----------------- |
| `react`                       | 19.3.1            |
| `react-dom`                   | 19.3.1            |
| `typescript`                  | 6.0.3             |
| `vite`                        | 8.4.4             |
| `@vitejs/plugin-react`        | 6.3.1             |
| `@mui/material`               | 9.6.0             |
| `@mui/icons-material`         | 9.6.0             |
| `@emotion/react`              | 11.14.0           |
| `@emotion/styled`             | 11.14.1           |
| `react-router-dom`            | 7.18.7            |
| `axios`                       | 1.22.0            |
| `lossless-json`               | 4.3.4             |
| `@tanstack/react-query`       | 5.108.7           |
| `react-hook-form`             | 7.93.0            |
| `@hookform/resolvers`         | 7.0.21            |
| `zod`                         | 4.6.7             |
| `eslint`                      | 10.17.0           |
| `typescript-eslint`           | 8.76.0            |
| `prettier`                    | 3.10.3            |
| `vitest`                      | 5.1.2             |
| `@testing-library/react`      | 16.3.3            |
| `@testing-library/jest-dom`   | 8.0.0             |
| `@testing-library/user-event` | 14.6.15           |
| `jsdom`                       | 31.3.0            |
| `axe-core`                    | 4.14.1            |

## Milestone 5.8: responsive, accessibility and performance review

[Detailed findings, changed files, validation and manual limitations](docs/milestone-5.8-review.md).

- Narrow-screen authentication headers stack; history pagination wraps; long alerts,
  account options and headers wrap without hiding financial amounts. Existing card-based
  history remains readable without introducing horizontal tables.
- Mobile navigation exposes one named modal. The profile popover has a named dialog and
  keyboard-operable actions. Theme input boundaries and two-tone focus rings have
  contrast regression coverage; controls retain touch targets and reduced-motion behavior.
- Route navigation focuses and announces the page heading. Returning from transfer/funding
  review restores a meaningful focus target; the active workflow step is identified.
- Screen rendering errors show a safe fallback inside the financial providers, preserving
  original idempotency keys and payloads. Recovery navigation never submits a payment.
  A separate outer boundary covers provider/bootstrap rendering failures conservatively.
- Existing lazy routes remain. Financial providers and authentication transport load on
  demand; once mounted, financial providers survive logout for original-actor recovery.
  No monetary parsing, authorization, idempotency or cache isolation guarantee is relaxed.
- 312 frontend tests and 5 isolated real-backend integration tests pass. Lint, strict
  type checking, formatting and the production build pass. No backend or Docker changes.

After `npm run build`, run `node scripts/bundle-report.mjs` to inspect deduplicated static
JavaScript dependency graphs from the Vite manifest. The entry falls from 576.69 to
489.44 kB; cold sign-in JavaScript falls from 754.42 to 668.77 kB. The authenticated
dashboard graph increases slightly (713.18 to 715.14 kB); splitting defers work instead
of eliminating all of it. Vite warnings remain enabled.

## Milestone 5.9: full-stack browser testing

[Architecture, scenarios, reconciliation, browser coverage and limitations](docs/milestone-5.9-review.md).

```sh
npm ci
npx playwright install chromium firefox webkit
# Requires Docker, Java and the Maven wrapper prerequisites used by the backend.
npm run test:fullstack
# Optional focused run; still provisions a fresh disposable stack:
python3 scripts/auth-integration.py --e2e --project=chromium-desktop
```

`test:fullstack` extends the existing real-HTTP runner: disposable PostgreSQL 17 →
actual Spring Boot/Flyway → independent loopback Vite proxy → Playwright browsers.
Backend packaging occurs in a temporary source copy, and Vite uses a temporary private
cache. Existing development servers, databases and ports are not reused or stopped.
The runner cleans up only its own process groups and newly named Docker container.

Playwright 1.66.0 and @axe-core/playwright 4.14.1 are development dependencies. Browser
projects cover desktop Chromium, Firefox and WebKit, a 320px Chromium touch phone and
a 768px WebKit touch tablet. Separate checks exercise real Chromium tab zoom at 200%
and 400% in a temporary profile, and server JWT expiry after the existing clock leeway.
The test-only zoom extension is created in temporary storage and never installed into
the user's browser. Screen-reader and physical-device checks remain manual.

Journeys cover registration, login, account creation, simulated funding, transfers,
details, histories, pagination, logout, duplicate confirmation, conflicting keys,
insufficient funds, authorization/ownership, session switching/expiry, network failure
and original-intent recovery after committed responses are lost. PostgreSQL verifies
exact balances, postings, balanced journals and terminal-payment/outbox consistency.
No monetary assertions use floating-point arithmetic.

`npm run test:e2e` is the internal Playwright command: it requires the runner's private
fixture environment and intentionally fails without it. Never point it at development
or production data. Retries are disabled. JWTs/auth state, traces, video and screenshots
are not persisted; test output redacts synthetic credentials and failure artifacts are
discarded. The existing five real-HTTP API-module tests run before browser tests.

Real-browser auditing identified enabled refresh buttons fading through low-contrast
disabled colors. Button color/background transitions are removed; the shadow transition
is retained. Existing financial, authorization and recovery behavior remains unchanged.

Validation: **298 backend + 312 frontend + 5 real-HTTP + 57 browser checks pass**.
Lint, strict type checking, formatting and production build pass. Final disposable
database: **143 payments, 130 balanced journals, 260 entries, 142 outbox events**,
with zero reconciliation mismatches. Milestone 5.9 is finalized as related commits on `feature/frontend`.
