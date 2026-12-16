# Milestone 5.9: full-stack integration and end-to-end testing

Work is finalized as related commits on `feature/frontend`. No backend business code,
Flyway migration or Docker configuration changed. Existing development processes and
data are preserved.

## Architecture and isolation

```text
Playwright UI + real HTTP fixtures
             ↓
independent loopback Vite /api proxy (private temporary cache)
             ↓
actual Spring Boot JWT/controllers/services/JPA/Flyway
             ↓
new disposable PostgreSQL 17 container
```

The existing Python real-HTTP runner is extended with `--e2e`; its original five
Vitest integration tests still run before browser tests. Packaging now uses a temporary
copy of backend sources, excluding target, Git, environment files and logs, so packaging
does not overwrite a developer's watched build output. Spring starts from a temporary
working directory with explicit classpath configuration and sanitized DB/JWT/Spring
settings. The runner never reads development database credentials or repository `.env`
files for the backend. Random credentials, issuer key, container name and loopback ports
belong only to this run. Vite has an independent cache and retains its supported
`--bypass-lock` mechanism for concurrent local servers.

Playwright refuses to start without the runner fixture. Its configured origin must be
loopback and the container must match the disposable naming convention. These checks
prevent accidental normal invocation against another environment; the fixture is trusted
runner input, not a production security boundary. Do not manually override it to target
development or production data. Tests mutate only this disposable database and backend.
Cleanup addresses only the runner's own process groups/container, including on failure.

Credentials and JWTs are kept in process memory/environment, not browser storage or
checked-in state. Browser traces, video and screenshots are off; failure artifacts are
discarded. The runner redacts synthetic passwords and bearer credentials in browser
output. No real user credentials are used.

## Scenarios and accounting assertions

Eleven journey/audit scenarios run in each of five browser projects, plus two separate
Chromium checks: **57 passing browser checks**.

| Scenario                          | Verification                                                                                                                                                                        |
| --------------------------------- | ----------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Complete customer/admin journey   | UI registration/login, account confirmation, admin simulated funding/details, customer transfer/details, ledger-backed history, exact final balances, logout                        |
| Duplicate confirmation            | Two synchronous confirmation clicks result in one HTTP financial POST and one posting                                                                                               |
| Lost committed transfer response  | Route forwards the real POST and discards its committed response; history navigation does not clear uncertainty; explicit retry retains exact body/key and returns original payment |
| Session switching                 | Another customer cannot access the original intent; private dashboard values switch correctly; original actor can recover after re-login                                            |
| Insufficient funds                | Real competing spend after review causes authoritative durable backend rejection; rejected payment posts no journal                                                                 |
| Key conflict                      | Changed amount with an existing key returns 409 and no duplicate posting                                                                                                            |
| Pending recovery                  | A canonical PENDING fixture has no postings; a 503 Location enables read-only status checking and same-key authenticated completion                                                 |
| Funding uncertainty and precision | Lost funding response replays once; exact 99,999,999,999,999,999.99 EUR funding and a 0.01 EUR transfer preserve every cent                                                         |
| Authorization and ownership       | Missing JWT 401, customer/admin role denial 403, non-owned resource and source denial 404, safe UI handling                                                                         |
| Network failure                   | Login and account reads show safe errors; explicit read retry succeeds without financial POST retry                                                                                 |
| Session expiry and reload         | Browser clock verifies immediate private-view cleanup; reload retains only an unresolved boolean marker and blocks unsafe replacement                                               |
| Pagination                        | Eleven real postings traverse payment and transaction pages with correct rows, direction and exact 0.11 EUR balance                                                                 |
| Rendered accessibility            | Main auth/customer/admin routes, active dialogs, profile/drawer keyboard behavior, touch navigation, full axe contrast checks                                                       |
| Enlarged content                  | 200% root text and 320px viewport reflow equivalent to 400% at 1280px                                                                                                               |
| Native Chromium zoom              | Real tab zoom at 200% and 400%, verified CSS viewport dimensions and no horizontal overflow across authenticated workspaces                                                         |
| Actual backend expiry             | A formerly valid JWT is rejected after real expiration plus the existing clock-skew allowance                                                                                       |

Auxiliary users/accounts are created through actual APIs; the complete journey registers
and creates its customer account through the UI. Administrator role provisioning and
one PENDING recovery fixture use SQL solely inside the fresh database, following the
existing fixture convention. The pending fixture uses the backend's canonical fingerprint;
no failure-injection endpoints or business behavior changes were added.

Frontend API response decoding, display and arithmetic remain lossless/bigint. Test
helpers send monetary decimals as exact JSON literals and compare SQL decimal strings.
Maximum-value comparisons never use native JSON number arithmetic. Journal checks verify
two entries, equal debits/credits and equality with the associated payment amount.
Customer balances reconcile to liability entries, system assets equal liabilities,
completed payments have journals, pending/rejected payments do not, and terminal payments
have exactly one matching outbox event with correct version, type, status, account IDs,
amount and currency. Pending payments have no event.

Representative final account pairs asserted per browser:

| Journey                                |                Source EUR | Destination EUR |
| -------------------------------------- | ------------------------: | --------------: |
| UI funding 100.10 and transfer 12.34   |                     87.76 |           12.34 |
| Committed response lost/replayed       |                     18.77 |            1.23 |
| Competing spend and insufficient funds |                     10.00 |           10.00 |
| Pending completion                     |                      3.77 |            1.23 |
| Maximum funding and cent transfer      | 99,999,999,999,999,999.98 |            0.01 |
| Unsent uncertain request/reload        |                      3.00 |            0.00 |

## Confirmed fix and review decisions

Real rendered audits reproduced insufficient contrast while an enabled refresh button
was still fading from disabled text colors (one captured ratio: 1.87:1). Shared button
styling now transitions only its shadow, allowing enabled text/background colors to
apply immediately. Cross-browser axe coverage includes these refresh controls without
suppressing color-contrast rules. Financial submission guards remain unchanged.

The runner's shared build/cache coupling was removed through temporary backend packaging
and a private Vite cache. Tests wait for the correct route heading, completed queries and
finite animations before auditing. Early harness failures involved modal-hidden headings,
expected authorization redirects, repeated balance labels and replay message wording;
these were corrected in tests without changing application behavior. Session-switch tests
also honor the existing intended-route return convention before checking dashboard data.

The backend uses `JwtValidators.createDefaultWithIssuer`, including Spring Security's
[default 60-second clock skew](https://docs.spring.io/spring-security/reference/servlet/oauth2/resource-server/jwt.html#oauth2resourceserver-jwt-validation-custom).
A request just after JWT exp is therefore not expected to fail immediately at the server.
The real-time test waits past that existing tolerance; frontend cleanup remains stricter
at exp. No JWT validity window or authorization rule was weakened.

## Browser and accessibility coverage

| Project                | Engine / viewport                           | Coverage                                           |
| ---------------------- | ------------------------------------------- | -------------------------------------------------- |
| chromium-desktop       | Chromium 160, 1440 × 900                    | Eleven common scenarios                            |
| firefox-desktop        | Firefox 162, 1440 × 900                     | Eleven common scenarios                            |
| webkit-desktop         | WebKit 27.2, 1440 × 900                     | Eleven common scenarios                            |
| chromium-touch-phone   | Chromium, 320 × 800, touch/mobile emulation | Eleven common scenarios including actual tap input |
| webkit-touch-tablet    | WebKit, 768 × 1024, touch/mobile emulation  | Eleven common scenarios including actual tap input |
| chromium-native-checks | Temporary Chromium profile                  | Native tab zoom and real server expiry             |

Playwright 1.66.0 and @axe-core/playwright 4.14.1 are development-only dependencies.
Rendered axe runs WCAG 2 A/AA, WCAG 2.1 A/AA, WCAG 2.2 AA and best-practice tags,
including color contrast. Assertions cover overflow, touch navigation, modal semantics,
keyboard containment/restoration and review/edit focus. Native zoom uses a tiny local
Manifest V3 extension in a new temporary profile, following the
[Playwright extension-testing pattern](https://playwright.dev/docs/chrome-extensions).
It has no network code and never accesses the developer's Chrome profile. The profile
and extension are removed when the check ends.

This completes automated authenticated browser/touch-emulation and Chromium zoom coverage
missing in Milestone 5.8. Physical touch devices, browser chrome zoom in Firefox/WebKit,
forced-color rendering and exhaustive hover/focus visual inspection are not certified.
**Screen-reader checks are separate and were not performed:** VoiceOver/NVDA reading
order, real speech announcements and assistive-technology interactions remain manual.
Automated axe results are not a WCAG conformance certification.

## Validation results

| Check                                   | Result                                                                                      |
| --------------------------------------- | ------------------------------------------------------------------------------------------- |
| Full backend `./mvnw test`              | **298 passed**, zero failures/errors/skips; PostgreSQL Testcontainers included              |
| Frontend `npm test`                     | **312 passed**, 22 files                                                                    |
| Real-HTTP integration suite             | **5 passed**, 4 files; rerun before the final browser matrix                                |
| `npm run test:fullstack` browser matrix | **57 passed**, six projects, zero retries; final browser duration approximately 4.5 minutes |
| `npm run lint`                          | Pass; zero lint warnings                                                                    |
| `npm run typecheck`                     | Pass; strict checks include browser tests/config                                            |
| `npm run format:check`                  | Pass                                                                                        |
| `npm run build`                         | Pass; entry approximately 489.47 kB / 155.20 kB gzip; normal warnings remain enabled        |
| `git diff --check`                      | Pass                                                                                        |

**672 passing checks** across backend, frontend, real-HTTP and browser suites (browser
project repetitions count as separate checks). Final database totals: **143 payments,
130 balanced journals, 260 ledger entries, 142 outbox events**. These comprise 130
completed payments, 12 durable rejections and the original single unposted pending
integration fixture. All terminal events match their payments and versions. Customer
balances, system assets/liabilities and per-journal amounts have **zero reconciliation
mismatches**. Pending/rejected payments have no financial journal; the pending fixture
has no outbox event. The representative exact balance assertions above all pass.

No backend financial or authorization defect was confirmed by this review. The only
application change is the shared button contrast correction. Temporary stack resources
were cleaned up; existing development frontend/Java processes remained running. Changes
are committed by responsibility on `feature/frontend`; no push or merge was performed.

## Commands

```sh
npm ci
npx playwright install chromium firefox webkit
npm run test:fullstack
# Focused debugging still creates a fresh stack:
python3 scripts/auth-integration.py --e2e --project=chromium-desktop
python3 scripts/auth-integration.py --e2e --project=chromium-desktop --grep=rendered
npm run lint
npm run typecheck
npm test
npm run format:check
npm run build
# From backend/:
./mvnw test
```

`npm run test:e2e` is an internal command requiring the runner fixture; no webServer
reuse or existing backend target is configured. Browser retries are disabled. The
full-stack runner requires Docker/PostgreSQL 17 image, Java/Maven and the installed
Node toolchain. The server-expiry test deliberately waits about two minutes in real time.

## Changed files

| Files                                                                       | Purpose                                                                                                                |
| --------------------------------------------------------------------------- | ---------------------------------------------------------------------------------------------------------------------- |
| `playwright.config.ts`, `e2e/environment.ts`                                | Browser projects, timeouts, disabled retries/artifacts and isolated fixture validation                                 |
| `e2e/helpers.ts`                                                            | Actual API fixtures, UI navigation, exact money requests and scoped SQL reconciliation                                 |
| `e2e/journeys.spec.ts`                                                      | Customer/admin journeys, failure/idempotency/session/authorization/pagination regressions                              |
| `e2e/accessibility.spec.ts`                                                 | Rendered axe, keyboard/touch, enlarged text and viewport reflow                                                        |
| `e2e/native-zoom.spec.ts`, `e2e/server-expiry.spec.ts`                      | Native zoom and actual backend token-expiry verification                                                               |
| `scripts/auth-integration.py`                                               | Reused disposable stack, temporary backend packaging, browser launch/cleanup, safe output and global accounting checks |
| `vite.config.ts`                                                            | Optional private test cache; normal development defaults preserved                                                     |
| `src/theme/theme.ts`                                                        | Remove low-contrast enabled/disabled button color fades                                                                |
| `package.json`, `package-lock.json`, `tsconfig.node.json`, `.gitignore`     | Dev dependencies, scripts, strict browser-test typing and ignored artifacts                                            |
| `README.md`, `docs/milestone-5.8-review.md`, `docs/milestone-5.9-review.md` | Usage, completed browser follow-up, findings/results and remaining manual checks                                       |

## Remaining limitations

The browser suite uses the actual frontend through an isolated Vite development server;
production assets are separately built and type checked. Production reverse-proxy/TLS,
multiple application instances, infrastructure crash orchestration and load testing are
outside this milestone. Exact timing-dependent PENDING creation uses a disposable SQL
fixture rather than a new backend failure hook. In-memory sessions/recovery payloads,
conservative reload warnings, lack of cross-tab recovery/background recovery and future
Kafka/fraud detection work remain unchanged. No business feature or endpoint was added.
