# Authentication and sessions — Phase 9.2

This replaces the previous access-token-only session model. No financial or fraud posting
rules change. Asynchronous admission remains disabled by default.

## Persistence and authority

Forward-only **V11__authentication_sessions.sql** adds `auth_sessions` (UUID, user FK,
role at authentication, created/absolute/idle expiry and nullable revocation timestamps)
and `auth_refresh_tokens` (32-byte SHA-256 digest PK, session FK, creation and nullable
consumption timestamps). There is at most one unconsumed refresh credential per session;
consumed digests are retained for reuse detection. User/session indexes support lookups.
V1–V10 are unchanged. No refresh credential is stored in plaintext or returned in JSON.

Access JWTs default to 300 seconds (maximum 900), retain issuer/audience/claim validation
and carry a `sid` UUID. Each bearer request checks current user status/role **and** the
active PostgreSQL session. Existing JWTs without `sid` require a new login. Default absolute
session lifetime is seven days; idle lifetime is 24 hours since renewal, bounded by absolute
expiry. Normal API activity does not itself extend idle expiry. Existing Spring JWT timestamp
clock skew remains; DB session expiry and revocation are checked without that grace.

Login authenticates the password and rechecks current eligibility in the session transaction.
It revokes only the session presented by the browser cookie, then creates a fresh session;
independent devices are not implicitly signed out. Rotation locks the session, rechecks
eligibility and the presented digest, consumes it, inserts the successor digest and renews
idle expiry in one transaction. Failure rolls back consumption. Reusing any consumed digest
revokes the entire session, including previously issued access JWTs. Denial revocation commits
before returning 401. Logout revokes server authority before clearing the cookie.

## HTTP contract and browser protections

| Endpoint                  | Contract                                                                                                                         |
| ------------------------- | -------------------------------------------------------------------------------------------------------------------------------- |
| `POST /api/auth/register` | Existing registration DTO/201; no role selection or session creation.                                                            |
| `GET /api/auth/csrf`      | 200 `{ "token": "..." }`, HttpOnly CSRF cookie, `Cache-Control: no-store`.                                                       |
| `POST /api/auth/login`    | Existing JSON login request/200 AuthResponse; also sets refresh cookie.                                                          |
| `POST /api/auth/refresh`  | No body required; refresh cookie + CSRF; 200 existing AuthResponse and rotated cookie.                                           |
| `POST /api/auth/logout`   | Refresh cookie + CSRF; 204 after revocation, expired cookie. Missing cookie is idempotent when no expected session is specified. |

AuthResponse remains `accessToken`, `tokenType`, `expiresIn`, `user`. Refresh/logout may carry
`X-Session-Id` from the in-memory JWT: a mismatch returns 401 without modifying another
session or clearing its cookie. Failures never issue a refresh-cookie deletion that could
overwrite a concurrent login. Generic errors disclose neither token nor session state.

Bootstrap CSRF immediately before each auth POST and send `X-CSRF-TOKEN` plus credentials.
Spring CookieCsrfTokenRepository validates the cookie/header pair; duplicate headers and
unapproved Origin/cross-site requests are rejected. Login also requires CSRF (login CSRF).
Financial APIs remain bearer-only; refresh cookies cannot authenticate them. Exact configured
origins have credentialed CORS; no wildcard. JSON CSRF/auth responses are not cacheable.

`securepay_refresh` and `securepay_csrf` are host-only, HttpOnly, SameSite=Strict, scoped to
`/api/auth`; Secure defaults true. Production must use HTTPS and a same-site frontend/API
(prefer the same-origin reverse proxy). Cross-site deployment is not supported by this cookie
policy. Never put signing keys or refresh credentials in VITE variables.

## Configuration and reproducible local setup

| Variable                    | Default / bounds                                                             |
| --------------------------- | ---------------------------------------------------------------------------- |
| `JWT_EXPIRATION_SECONDS`    | `300`, 1–900 seconds                                                         |
| `AUTH_SESSION_ABSOLUTE_TTL` | `P7D`, at most `P30D`                                                        |
| `AUTH_SESSION_IDLE_TTL`     | `PT24H`, positive and no longer than absolute TTL                            |
| `AUTH_COOKIE_SECURE`        | `true`; explicit `false` permitted only with loopback origins                |
| `AUTH_ALLOWED_ORIGINS`      | `http://localhost:5173,http://127.0.0.1:5173`; exact comma-separated origins |

For HTTP localhost development explicitly set `AUTH_COOKIE_SECURE=false` in the backend
process environment and use the Vite `/api` proxy; keep the actual browser origin in the
allowlist. Use the same hostname consistently. Outside loopback require HTTPS/Secure.
The existing isolated HTTP/browser runner generates credentials, owns disposable PostgreSQL,
chooses unused ports and configures its exact loopback origin; development data is untouched.

## Frontend lifecycle and payment recovery

AuthProvider restores from the cookie on mounting and keeps access JWTs only in memory.
It renews near expiry and on eligible 401s. A single-flight promise plus a serialized auth
transport coordinate requests; Web Locks additionally coordinate tabs where supported.
Auth requests are not aborted midway: a later login/logout waits for earlier cookie changes.
Strict one-use rotation intentionally has no refresh grace window. Two uncoordinated requests
using the same credential trigger reuse protection and require reauthentication; older browsers
without Web Locks have only per-tab serialization.

Same-session renewal preserves the actor object/revision and private cache. Genuine logout,
actor switch or failed renewal fences stale callbacks and clears query/mutation caches.
Explicit login/logout broadcasts a credential-free invalidation to other tabs. No token or
original financial intent is shared between tabs. GET/HEAD can replay once after renewal;
**financial POSTs are never automatically repeated**. Existing original key/payload recovery,
boolean unresolved markers and server idempotency remain authoritative.

A failed server logout clears local state immediately and stores only
`securepay.auth.logoutPending=1`. Restoration first retries logout, never silently restores
that cookie. A warning asks for explicit sign-in if confirmation is unavailable. A reload
can restore authentication but cannot restore an original payment key/payload; existing
uncertain-payment markers still block replacement. Viewing history never clears them.
Revocation takes effect on subsequent authentication checks and cannot cancel already-authenticated
in-flight transactions. Already accepted payments may complete after logout subject to their existing financial/fraud
gates; revocation blocks new authenticated commands, not committed financial intent.

## Validation and remaining scope

Focused commands (from backend / frontend respectively):

```sh
./mvnw -Dtest=AuthSessionPropertiesTest,AuthSessionIntegrationTest,AuthIntegrationTest,JwtServiceTest,PaymentApiIntegrationTest,FraudReviewApiIntegrationTest,CustomerPaymentLifecycleIntegrationTest,ObservabilitySecurityIntegrationTest,FinancialHttpSmokeTest test
npm test -- src/context/AuthProvider.test.tsx src/pages/AuthPage.test.tsx src/api/session.test.ts src/context/TransferProvider.test.tsx src/context/FundingProvider.test.tsx src/context/ReviewDecisionProvider.test.tsx
npm run lint
npm run typecheck
npm run format:check
npm run build
python3 scripts/auth-integration.py --e2e --project=chromium-desktop --grep='cookie session restoration|automatic renewal and concurrent|session expiry clears'
```

Observed focused results: **161 backend**, **82 frontend**, **6 real-HTTP** and **3 Chromium**
checks passed; lint, typecheck, formatting and production build passed. The isolated financial
checks reported zero mismatches. Backend coverage includes a V10 → V11 upgrade, rollback,
concurrent reuse/logout, eligibility and encoded-path CSRF protection. Full regression is
reserved for Phase 9 completion. Detailed evidence is recorded in PLAN.md.
No device/session-management UI, revoke-all endpoint, password-reset/MFA/admin bootstrap,
rate limiter, automatic expired-row cleanup or production TLS qualification is included.
Retain consumed hashes until session expiry for reuse detection; operators may delete only
expired sessions (FK cascades their hashes) under an approved retention policy. No scheduler
or global session-count cap is supplied. DB availability is required for every bearer request;
failure denies authority. Lost refresh responses cannot recover a successor secret; explicitly
sign in again with existing financial recovery safeguards. Production header, secret/key
rotation, capacity and cross-browser qualification remain later Phase 9 work.
