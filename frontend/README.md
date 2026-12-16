# SecurePay frontend — Phase 5, Milestone 5.4

React/TypeScript/Vite application with a navy banking design system, responsive
layouts, functional registration/login, and role-protected customer/admin workspaces.
The customer dashboard, account listing, account details and creation dialog use real
account APIs. Payment, transfer and funding interfaces remain placeholders.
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
Authenticated dashboard/account pages fetch the current customer's accounts. Remaining business placeholders make no requests.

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
  pages/        # Login/registration, dashboard, account pages and remaining placeholders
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
used by login and registration forms; financial forms remain out of scope.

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
123 unit/component tests cover exact monetary parsing/formatting, account API contracts,
account creation/invalidation, ownership errors, responsive account pages, and authentication contracts, safe errors, login/registration,
profile verification, guest/role guards, intended destinations, pending submission,
logout/cache cleanup, expiration, overlapping sessions and stale response isolation,
plus existing responsive navigation, shared states and environment validation.
The normal suite mocks network calls. Two separate real HTTP tests use the frontend API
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
| `/payments`           | Customer payments                                             |
| `/admin`              | Redirect to `/admin/dashboard`                                |
| `/admin/dashboard`    | Admin dashboard                                               |
| `/admin/funding`      | Simulated funding placeholder                                 |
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
It checks the test user count and verifies three EUR ACTIVE zero-balance bank accounts
each have a corresponding customer ledger account. It preserves any existing Vite
development server by starting a separate proxy with `--bypass-lock`. It checks cleanup and removes the container and servers in `finally`.
Do not run the integration test directly against a development or production API.
Credentials and server logs are kept out of test output; temporary logs are deleted.
The script does not read repository `.env` files for the backend or reuse development data.

### Remaining limitations

Client route guards improve navigation; the backend remains the authorization boundary.
No refresh tokens, cross-tab logout, server-side JWT revocation, password reset or background
profile polling are available. An inactive user is rejected by the backend on the next
request; idle client profile data is not continuously refreshed. In-memory sessions are
intentionally lost on reload. Real browser/device and assistive-technology review remains
manual; automated UI tests run in jsdom, while integration validates real HTTP/API contracts.
The production build succeeds with a Vite advisory for the 545 kB initial JavaScript
chunk (176 kB gzip); further bundle splitting remains future performance work.
No payment/transfer/funding UI, transaction history, Kafka, fraud detection or backend changes
are included. All Milestone 5.4 changes remain uncommitted on `feature/frontend` for review.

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
