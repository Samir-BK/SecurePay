# Phase 5 completion report — Milestone 5.10

Reviewed and validated on **2026-12-17**, exclusively on `feature/frontend`. The
educational customer/admin frontend scope is implemented. Finalization changes are committed on `feature/frontend` for pull-request review.
Merging is a separate step; this finalization does not merge or deploy the branch.

[Root full-stack setup](../../README.md) · [Frontend architecture and operations](../README.md)

## Milestones 5.1–5.10

| Milestone                                         | Implemented result                                                                                                                                  | Current verification                                                                                           |
| ------------------------------------------------- | --------------------------------------------------------------------------------------------------------------------------------------------------- | -------------------------------------------------------------------------------------------------------------- |
| 5.1 — Initialization                              | React/TypeScript/Vite, MUI/icons, routing, Axios, Query, RHF/Zod, strict tooling, validated environment and layered folders                         | Clean locked install, lint/typecheck, smoke/component tests and production build                               |
| 5.2 — Design, layout and routing                  | Shared navy theme, auth/customer/admin layouts, responsive navigation and reusable states; original placeholders replaced by later functional pages | Layout/route regressions, rendered browser audits and touch navigation                                         |
| 5.3 — Authentication                              | Real register/login/profile contracts, memory-only JWT, session expiry/logout/cache cleanup, role guards and safe return paths                      | Auth/form/transport regressions, UI registration/login/logout, switching and actual backend expiry             |
| 5.4 — Customer accounts                           | Real dashboard, listing, details and bodyless account creation, exact totals and ownership errors                                                   | Account lifecycle/API/monetary tests and full-stack account/ledger creation                                    |
| 5.5 — Transfers                                   | Details/review/result, source ownership, exact validation, one original key/payload and explicit uncertain recovery                                 | Duplicate confirmation, committed response loss, conflicting key, insufficient funds and original-actor replay |
| 5.6 — Payment/transaction history                 | Paginated ownership-scoped lifecycle lists/details and completed account ledger history; no unsupported filters                                     | API/RTL paging and real-browser eleven-row pagination, direction and exact amount checks                       |
| 5.7 — Administrator funding                       | Real access-check dashboard, simulated-only funding/review/result and known-UUID payment inspection                                                 | ADMIN/CUSTOMER isolation, exact maximum funding, response-loss replay and SQL reconciliation                   |
| 5.8 — Responsive/accessibility/errors/performance | Reflow, focus/dialog semantics, safe rendering boundaries and deferred route/transport/provider loading                                             | jsdom semantics plus later real-browser contrast, touch and native zoom; recorded bundle comparison            |
| 5.9 — Full-stack E2E                              | Disposable PostgreSQL, actual Spring Boot, private Vite proxy/cache, Playwright and exact SQL reconciliation                                        | 57 checks in six browser projects, alongside five real-HTTP API-module checks                                  |
| 5.10 — Documentation/finalization                 | Current root/frontend guides, all-milestone report, full branch audit, verified commands and obsolete placeholder cleanup                           | Fresh complete validation below; no runtime business change; final documentation submitted for review          |

No unsupported platform statistics, administrator customer/account search, Kafka publisher
or fraud detection was introduced. Simulated funding is labeled throughout the product.

## Architecture and invariants

Pages/layouts use reusable MUI components and owner-scoped query hooks. API modules attach
an in-memory bearer token, validate backend DTOs and decode financial JSON losslessly.
Zod/RHF handle forms; bigint cents handle money. Neither browser routing nor client checks
replace backend authorization. Actor identity comes exclusively from the validated JWT.

Spring controllers/services retain package-by-layer boundaries. Flyway V1/V2/V3 and JPA
mappings remain unchanged by Phase 5. Database constraints enforce payment/journal
consistency, immutable balanced entries and reconciled nonnegative customer balances.
Acceptance commits an independent PENDING intent; deterministic payment/user/account
locking and bounded posting retries protect the later atomic ledger/balance/status/outbox
transaction. Durable business rejections have no financial journal.

Client financial mutation retries are never automatic. Confirmed transfer/funding records
retain the original cryptographic key and immutable payload through navigation and
original-actor re-login, isolated from other users. Known IDs support read-only checking
before explicit replay. Memory-only payloads are lost on reload; only unresolved boolean
markers persist and conservatively block replacement. Viewing history never clears that
warning. Account creation has no backend idempotency contract, so an uncertain creation
needs a read-only refresh and cannot promise exactly-once behavior across lost responses.

JWTs never enter browser storage, URLs, query data or Axios defaults. The provider
validates the profile after login; synchronous session revisions prevent actor-changing
request dispatch and stale responses. Logout/expiry cancels private work and clears query
and mutation caches while retaining isolated original financial intents. The frontend
expires at exp/expiresIn; the existing backend clock-skew allowance is unchanged.

Full routes, API contracts, environment values and operational recovery decisions are
in the [frontend guide](../README.md); transaction/database guarantees remain detailed in
the [payment contract](../../backend/docs/payment-api.md).

## Final validation

Validation host: **Java 21.0.12.1**, Maven wrapper distribution **3.10.3**, Node **24.21.0**,
npm **11.19.0**, PostgreSQL **17**, Spring Boot **4.2.0**, Vite **8.4.4**. The lockfile
records the remaining exact installed frontend versions.

| Suite/check                                             | Final result                                                                   |
| ------------------------------------------------------- | ------------------------------------------------------------------------------ |
| `cd backend && ./mvnw test`                             | **298 passed**, zero failures/errors/skips; PostgreSQL Testcontainers included |
| `cd frontend && npm test`                               | **312 passed**, 22 files                                                       |
| Real-HTTP integration inside `npm run test:fullstack`   | **5 passed**, 4 files                                                          |
| Playwright inside `npm run test:fullstack`              | **57 passed**, six projects, zero retries; approximately 4.5 minutes           |
| `npm run build`                                         | Pass; strict compilation and normal Vite warnings enabled                      |
| Temporary clean `npm ci`                                | Pass; 322 packages installed, audit reported zero vulnerabilities              |
| Isolated `npm run preview -- --port <temporary-port>`   | Root, SPA deep link and built module returned 200; no API requests made        |
| `docker compose --env-file .env.example config --quiet` | Pass using placeholders; did not start/change development Compose services     |
| `npm run lint`                                          | Pass                                                                           |
| `npm run typecheck`                                     | Pass                                                                           |
| `npm run format:check` and root Markdown check          | Pass                                                                           |
| `git diff --check main` and local documentation links   | Pass                                                                           |

There are **672 passing test checks** across the four suites above. Browser project
repetitions count separately; this is not a claim of 672 distinct user journeys. The
full-stack command reruns both the HTTP suite and browser matrix. Direct internal
integration/browser commands require runner-owned fixtures; arbitrary development or
production targets are not supported.

The clean install emitted npm's nonblocking transitive `fsevents` allowScripts warning;
no script-approval policy was changed. All validation uses the installed locked tree.
Persistent development startup commands were checked against current configuration;
Compose `up` and backend startup against the user's development database were deliberately
not executed. Actual application startup was verified in the disposable runner instead.
No external production deployment was performed.

### Accounting verification

The fresh full-stack run produced **143 payments: 130 COMPLETED, 12 REJECTED, 1 PENDING**;
**130 balanced journals, 260 ledger entries and 142 outbox events**. The remaining PENDING
record is the intentional unposted HTTP history fixture. Terminal payments each have
exactly one matching event; pending payments have none. Event identity, type, status,
account IDs, exact amount/currency and aggregate version match the payment. Completed
payments have matching two-line journals; rejected/pending records have no journal.
Customer balances reconcile to liability entries, and system assets equal liabilities:
**zero balance, journal, payment-state or outbox reconciliation mismatches**.

| Browser journey                                          |          Exact source EUR | Exact destination EUR |
| -------------------------------------------------------- | ------------------------: | --------------------: |
| Funding 100.10, transfer 12.34                           |                     87.76 |                 12.34 |
| Lost committed response and same-key replay              |                     18.77 |                  1.23 |
| Competing spend and durable insufficient-funds rejection |                     10.00 |                 10.00 |
| Pending authenticated completion                         |                      3.77 |                  1.23 |
| Maximum funding and cent transfer                        | 99,999,999,999,999,999.98 |                  0.01 |

Fixtures, admin promotion and canonical PENDING SQL seeding occur only in the newly named
disposable database. Backend packaging uses a temporary source copy, and Vite has its own
port/cache. Cleanup addresses only owned process groups/container. No development data was accessed and no existing process was targeted by cleanup;
no development credentials were printed. The final host check found the original Java
processes running, but development port 5173 was inactive. Its process was not targeted
by cleanup and was not restarted by this task.

## Performance

Compare the measured pre-5.8 baseline from the [5.8 report](milestone-5.8-review.md) with
the final 5.10 production build. Decimal kB = 1,000 bytes. Graphs deduplicate recursive
static JS imports from the Vite manifest, excluding HTML/CSS/assets and later triggered
dynamic imports. Gzip columns consistently sum Node gzipSync output per file; they are
estimates, not real transfer timings or Brotli/CDN measurements.

| JavaScript metric        | Pre-5.8 kB | Final kB |  Change | Earlier gzip kB | Final gzip kB |
| ------------------------ | ---------: | -------: | ------: | --------------: | ------------: |
| Main entry               |    576.688 |  489.473 | −15.12% |         183.692 |       153.736 |
| Initial static graph     |    577.467 |  490.252 | −15.10% |         184.140 |       154.184 |
| Cold sign-in graph       |    754.423 |  668.803 | −11.35% |         245.339 |       216.180 |
| Customer dashboard graph |    713.180 |  715.178 |  +0.28% |         233.174 |       238.279 |

Lazy pages/layouts, auth transport on submission, pure shared UUID validation and deferred
financial providers reduce initial work without dropping recovery state on logout.
Individual Material Icon imports are retained. The authenticated dashboard graph grows
slightly and has a larger summed gzip size: splitting defers work rather than eliminating
it. Shared React/router/query/theme/validation runtime remains substantial. No warning
threshold is raised and no warnings are suppressed. Vite's own compressor reports about
489.47 kB / 155.20 kB gzip for the final entry; it differs slightly from Node gzip totals.
No Core Web Vitals, production latency or Lighthouse score improvement is claimed.

Reproduce the final measurement from frontend/: `npm run build`, then
`node scripts/bundle-report.mjs`. Earlier baseline figures are historical measurements,
not a fresh checkout benchmark produced by this milestone.

## Accessibility and browser coverage

- Desktop Chromium 160, Firefox 162 and WebKit 27.2 at 1440 × 900.
- Chromium touch/mobile emulation at 320 × 800 and WebKit touch/tablet at 768 × 1024.
- Eleven shared scenarios in each project; separate Chromium native-tab zoom at 200%/400%
  and actual backend expiry make 57 checks. Native zoom uses a local test extension and
  temporary browser profile, never the developer's Chrome profile.
- Rendered axe-core checks include WCAG 2 A/AA, WCAG 2.1 A/AA, WCAG 2.2 AA and best-practice
  tags with color contrast enabled. Automated checks cover routes, modal semantics,
  keyboard containment/restoration, profile actions, review/edit focus and touch navigation.
- Enlarged root text at 200%, 320px reflow and actual Chromium 200%/400% zoom are tested.
  Native zoom assertions verify changed CSS viewport dimensions and no horizontal overflow.
- A real disabled-to-enabled refresh-color fade with insufficient contrast was fixed in
  5.9; all repeated rendered audits pass with immediate enabled colors. Earlier 5.8 checks
  also fixed nested mobile dialogs, profile region semantics, input contrast and focus.

**Screen-reader checks are separate and have not been performed.** VoiceOver/NVDA speech,
reading order and asynchronous announcements remain manual, alongside physical devices,
software keyboards/landscape interaction, forced colors, exhaustive hover/focus visual
review and Firefox/WebKit native browser-chrome zoom. Axe results and emulation do not
certify WCAG conformance. The 5.8 browser-access gaps were addressed by 5.9 automated real
engines, touch emulation and native Chromium zoom; remaining manual gaps are not concealed.

## Complete branch review against main

The reviewed local main is **9b014e2**; the feature HEAD before finalization
is **41590fe**. The committed Phase 5 diff contains 154 frontend paths; no backend,
Flyway, Compose or backend environment-template change is present. The complete review
also includes the current root/frontend documentation updates and placeholder removal.
This historical comparison used local main. Before publication, origin/main was refreshed:
**ac60df5** already includes the frontend implementation through PR #1. The new finalization
pull request is therefore limited to the four documentation/placeholder changes below;
it introduces no application or backend change.

Checks across branch-added files found no private keys, live token patterns, literal
JWTs, working environment secrets, generated dependency/build/test artifacts, temporary
runtime files, or production console/debugger statements. Fixtures use generated or
explicitly synthetic credentials. Failure artifacts and auth traces are not retained.
All production dependencies have direct functionality or required peer/runtime roles;
Emotion and Testing Library DOM peers are intentional. Lockfile consistency and the
clean npm ci were verified; no dependency was removed or added during finalization.

Confirmed finalization fixes:

1. Root documentation incorrectly listed the frontend as a future phase and lacked a
   reproducible integrated setup. It now describes actual features, Compose scope,
   backend/frontend environments, API security, development and test workflows.
2. The frontend README accumulated old placeholder/file inventories and statements that
   browser review was entirely manual. It is now a current operational/architecture guide,
   linking historical evidence instead of presenting it as current limitations.
3. `src/utils/.gitkeep` remained despite the populated directory. The obsolete placeholder
   is removed. No runtime application or backend change was necessary in 5.10.

No additional business/security defect was confirmed by this final review. Prior session,
financial recovery, monetary and contrast fixes remain intact and covered by the rerun.
Static scanning and test coverage are evidence, not proof that no vulnerability can exist.

## Remaining technical debt and future phases

| Area                  | Remaining work / boundary                                                                                                                                                                           |
| --------------------- | --------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Recovery              | No background PENDING worker, cross-tab recovery or persisted original payload/key; unavailable recovery details conservatively block new intents and may require support                           |
| Sessions              | No refresh tokens, cross-tab logout, server JWT revocation or continuous eligibility polling; existing clock skew is unchanged                                                                      |
| Security/deployment   | Production TLS/routing/CORS/hosting policy, rate limiting/quotas and least-privileged database runtime roles remain separate work                                                                   |
| Read freshness/scale  | No live balance subscriptions; admin funding does not invalidate a remote customer's cache; accounts unpaginated; deep offset/count pagination can be costly and concurrent inserts can shift pages |
| Accounting evolution  | Fingerprint format has no stored version; no fees/split journals, reservations, reversals, status-modification API or external bank settlement                                                      |
| Accessibility         | Manual assistive-technology/physical-device/forced-color coverage remains open; no conformance certification                                                                                        |
| Performance/testing   | Real deployment Web Vitals/load tests, production TLS/reverse-proxy tests, multi-instance and crash orchestration are not covered by the local Vite browser suite                                   |
| Future product phases | Kafka/outbox publishing and consumer deduplication; fraud detection/ML workflow are not implemented                                                                                                 |

## Changed files and readiness

| File                                  | Finalization change                                                                                                        |
| ------------------------------------- | -------------------------------------------------------------------------------------------------------------------------- |
| Root `README.md`                      | Current full-stack architecture/features, actual Compose and backend environment setup, verification and corrected roadmap |
| `frontend/README.md`                  | Current technology/layers/routes, API integration, session/cache/money/recovery, commands and limitations                  |
| `frontend/docs/phase-5-completion.md` | All ten milestones, final evidence, performance/accessibility, complete branch audit and technical debt                    |
| `frontend/src/utils/.gitkeep`         | Removed unused placeholder from a populated source directory                                                               |

The implementation is review-ready for the educational Phase 5 scope, subject to the
explicit manual accessibility and production-hardening limitations above. Finalization
is **not** a production-readiness certification. These four changes are committed on
`feature/frontend` for pull-request review; existing backend behavior,
migrations and Docker configuration are preserved. No new business feature is introduced.
