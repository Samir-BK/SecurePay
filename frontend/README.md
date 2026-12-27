# SecurePay frontend

The web app for customers (accounts, transfers, history) and administrators (funding, fraud
reviews, audit).

React · TypeScript · Vite · Material UI · TanStack Query · React Hook Form · Zod

[Back to the main README](../README.md) · [Live demo](https://securepay.samirbk.dev) · [Screenshots](../README.md#screenshots)

## How it is built

```mermaid
flowchart TD
    P[pages] --> H[hooks: queries and mutations]
    H --> A[api: Axios client and session handling]
    A -->|/api| B[Spring Boot backend]
    A --> Z[schemas: validate every response]
    CTX[context: sign-in and unfinished payments] --> H
```

## What is worth looking at

- **Exact money:** amounts are parsed without floating point and held as `bigint` cents.
- **Safe payments:** a review step, one idempotency key per transfer, and no automatic retry.
  If the outcome is unknown, the app blocks a replacement payment.
- **Safe sessions:** access tokens stay in memory, refresh tokens are HttpOnly cookies.
- **Accessibility:** keyboard navigation, focus management and automated axe checks.
  Screen-reader and physical-device testing has not been done.

## Pages

| Route                                                       | Who      | Page                                        |
| ----------------------------------------------------------- | -------- | ------------------------------------------- |
| `/auth/register`, `/auth/login`                             | Public   | Registration and sign-in                    |
| `/dashboard`, `/accounts`, `/accounts/:id`                  | Customer | Balances and accounts                       |
| `/transfers`, `/payments`, `/payments/:id`                  | Customer | Send money and track it                     |
| `/admin/dashboard`, `/admin/funding`, `/admin/payments/:id` | Admin    | Overview, simulated funding, payment lookup |
| `/admin/fraud-reviews`, `/admin/audit-logs`                 | Admin    | Review queue and audit history              |

## Folder layout

```text
src/
  pages/ layouts/ routes/      Screens, shells and route guards
  components/ theme/ assets/   Shared UI
  hooks/ context/              Data fetching and shared state
  api/ schemas/ types/         Backend calls and validation
  config/ utils/               Settings, money and message helpers
e2e/  e2e-async/               Playwright browser tests
```

## Run it

You need Node 24 ([`.nvmrc`](.nvmrc)) and the [backend](../backend/README.md) on port 8080.

```sh
cd frontend
npm ci
npm run dev                 # http://127.0.0.1:5173, proxies /api to the backend
```

| Command                             | Purpose                                                                                             |
| ----------------------------------- | --------------------------------------------------------------------------------------------------- |
| `npm test`                          | Unit and component tests                                                                            |
| `npm run lint`, `npm run typecheck` | Static checks                                                                                       |
| `npm run build`                     | Production build                                                                                    |
| `npm run test:fullstack`            | Browser tests against a real backend and a disposable database (needs Docker, Java 21 and Python 3) |

Run `npx playwright install chromium firefox webkit` before the first browser test.

## Read more

- [Detailed reference](docs/reference.md): routes, environment variables, sessions, recovery
- [Fraud review screens](docs/fraud-reviews.md)
- [Customer payment status](../docs/customer-payment-lifecycle.md)
