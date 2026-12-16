# Milestone 5.8 review

Implemented and finalized as related commits on `feature/frontend`. Existing Milestones 5.6
and 5.7 work is preserved. No backend source, migrations, endpoints or Docker files changed.

## Findings and changes

| Finding                                                                            | Resolution and regression coverage                                                                                                                              |
| ---------------------------------------------------------------------------------- | --------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Narrow authentication header could crowd branding and workspace link               | Stack on phones; native Chrome sign-in review at 320 CSS px                                                                                                     |
| History controls and long financial/account text could exceed constrained rows     | Flex-wrapping pagination, shrinkable headers, wrapping alert/menu content; route/viewport semantics tests with long names and maximum balances                  |
| Mobile drawer exposed nested dialogs, one unnamed                                  | Put dialog identity/label on the actual Drawer paper; axe modal audit and existing focus trap/Escape tests                                                      |
| Profile information was outside an accessible region when its menu opened          | Named modal popover containing profile information and a labeled action menu; axe and Escape/Tab focus-restoration tests                                        |
| Input boundaries and old light focus ring lacked reliable surface contrast         | Explicit enabled input border and two-tone focus ring; numerical AA contrast tests for shared theme tokens                                                      |
| Client navigation did not consistently focus or announce the new page              | Wait for page-ready signal, focus h1 after navigation, polite announcement; preserve initial skip-link tab order; handle equal-title routes                     |
| Editing transfer/funding review removed the focused button without restoring focus | Restore page-heading focus; mark current step; both workflows covered by review/edit accessibility regressions                                                  |
| Render failures could blank the application                                        | Screen boundary provides a focused safe fallback and recovery navigation inside financial providers; separate conservative outer boundary for provider failures |
| Initial graph eagerly loaded financial state and HTTP transport                    | Lazy financial providers and auth transport; pure UUID schema and type-only transport error detection keep lossless/payment/Axios dependencies off idle sign-in |

Existing labels, required/invalid states, field descriptions, RHF error focus, landmark
structure, skip links, semantic status text, touch targets, responsive cards, reduced
motion and role guards were reviewed. History uses cards/definition lists rather than
wide tables; no new server filters or business features were introduced.

Error handling continues to translate server failures into safe messages. No raw
exception details appear in the render fallback. The screen boundary does not reload,
clear warnings or POST on recovery. Original financial providers remain mounted through
screen errors and, once loaded, logout/relogin. Tests verify unchanged payload/key on
explicit retry and hiding another user's intent. The outer boundary cannot preserve a
failed provider subtree; its fallback offers conservative verification guidance without
an automatic reset. Session revisions, synchronous credential binding, JWT memory-only
storage, abort/cancel behavior and private query/mutation-cache cleanup remain in place.

## Accessibility verification and limits

The automated suite uses **axe-core 4.14.1** with WCAG 2 A/AA, WCAG 2.1 A/AA,
WCAG 2.2 AA and best-practice tags. It runs the 11 main authentication, customer and
administrator routes at **320, 768 and 1440 CSS-pixel breakpoints**, plus open navigation,
profile/account dialogs, invalid forms and transfer/funding review states. Additional
regressions cover keyboard focus restoration, navigation announcements, equal-title
routes and financial error recovery. All automated assertions pass.

These are jsdom semantics/breakpoint tests, **not rendered layout measurements**.
Axe color-contrast is explicitly disabled in jsdom because it cannot evaluate actual
rendered colors/layout there. A separate numerical regression checks normal text and
semantic action colors at 4.5:1 and enabled input/focus boundaries at 3:1 against shared
light surfaces; the white part of the focus ring covers the dark navigation background.
This does not replace checking every composed/hover/forced-color state in a browser.

Native Chrome visually verified the sign-in layout at **320 × 800 CSS pixels**: stacked
header, readable fields/actions and no visible horizontal overflow. Further authenticated
browser checks were attempted using an isolated backend/PostgreSQL review fixture.
The browser connector was unavailable, and native Chrome subsequently returned no web
content accessibility tree and a blank screenshot despite the isolated server responding.
Those checks could not be completed. The temporary review server/database were stopped.
`python3 scripts/auth-integration.py --review` can recreate disposable synthetic fixtures
for a human reviewer; it never uses the development database. Its public dummy password
is test-only and no real credentials/tokens are printed.

Still required manually: full authenticated mobile/tablet/desktop visual walkthrough,
200% text enlargement and 400% browser zoom/reflow, focus visibility beneath sticky
headers, physical touch/landscape interaction, forced colors and reduced-motion rendering,
and VoiceOver/NVDA reading/announcements across dialogs, forms and asynchronous outcomes.
This is an applicable WCAG audit with documented gaps, **not a WCAG conformance claim**.

## Performance measurements

Measured on the same installed dependency tree using production Vite builds before and
after this milestone. Decimal kB = 1,000 bytes. Graphs deduplicate recursive static JS
imports from `dist/.vite/manifest.json`; they exclude CSS, assets, HTML and subsequent
user-triggered dynamic imports. Gzip below sums Node `gzipSync` results for individual
files, consistently for both builds; it is an estimate, not measured network latency.

| JavaScript metric        | Before kB | After kB |  Change | Before gzip kB | After gzip kB |
| ------------------------ | --------: | -------: | ------: | -------------: | ------------: |
| Main entry chunk         |   576.688 |  489.438 | −15.13% |        183.692 |       153.708 |
| Initial static graph     |   577.467 |  490.217 | −15.11% |        184.140 |       154.156 |
| Cold sign-in graph       |   754.423 |  668.768 | −11.35% |        245.339 |       216.143 |
| Customer dashboard graph |   713.180 |  715.143 |  +0.28% |        233.174 |       238.228 |

The dashboard graph includes financial providers and the dashboard/layout dependencies;
it excludes earlier sign-in form/transport chunks that may remain cached after login.
The larger authenticated gzip graph is a real splitting/shared-chunk trade-off, not a
claimed improvement. The main entry still contains shared React/router/query/theme and
validation runtime; further optimization needs actual deployment profiling. No latency,
Core Web Vitals or Lighthouse score improvement is claimed.

Vite itself reports approximately **576.7 → 489.4 kB**, **185.45 → 155.17 kB gzip**
for the entry using its compressor. The final normal build produces no >500 kB chunk
advisory. No warning threshold, warning handler or dependency safety behavior was changed.
Reproduce the final graph report with:

```sh
npm run build
node scripts/bundle-report.mjs
```

## Validation

| Command                               | Result                                                                             |
| ------------------------------------- | ---------------------------------------------------------------------------------- |
| `npm run lint`                        | Pass; zero lint warnings                                                           |
| `npm run typecheck`                   | Pass; strict TypeScript                                                            |
| `npm test`                            | **312 passed**, 22 files; 46 additional tests since the 266-test baseline          |
| `python3 scripts/auth-integration.py` | **5 passed**, 4 integration files; actual backend/Vite proxy/disposable PostgreSQL |
| `npm run format:check`                | Pass                                                                               |
| `npm run build`                       | Pass; standard warnings enabled                                                    |
| `git diff --check`                    | Pass                                                                               |

The isolated HTTP suite verifies registration/login/profile, accounts and ownership,
transfers, payment/transaction histories and administrator funding, including duplicates,
durable rejection and pending recovery. SQL verification: source/destination **87.66 /
12.34 EUR**, funded customer **25.68 EUR**, frozen fixture **0.00 EUR**, **4 balanced
journals, 8 entries, 6 outbox events**, one unposted pending transfer, and **zero
reconciliation mismatches**. Seven synthetic users were verified; no development data
was accessed. Integration tests exercise API modules over real HTTP, not browser DOM.

## Milestone 5.8 changed files

Milestones 5.6 and 5.7 are committed separately by responsibility; this inventory isolates
the 5.8 work rather than attributing those features to this review.

| Files                                                                                                                                        | Purpose                                                                                  |
| -------------------------------------------------------------------------------------------------------------------------------------------- | ---------------------------------------------------------------------------------------- |
| `src/theme/theme.ts`                                                                                                                         | Contrast, focus, wrapping and touch-target defaults                                      |
| `src/layouts/AuthLayout.tsx`, `src/components/PageHeader.tsx`, `src/components/HistoryPagination.tsx`                                        | Narrow-view header/pagination reflow                                                     |
| `src/components/MobileNavigation.tsx`, `src/components/UserMenu.tsx`                                                                         | Correct modal semantics and keyboard behavior                                            |
| `src/components/RouteAccessibility.tsx`, `src/hooks/usePageTitle.ts`                                                                         | Page-ready focus and announcements                                                       |
| `src/components/RenderErrorBoundary.tsx`, `src/App.tsx`, `src/main.tsx`                                                                      | Safe screen/bootstrap failure handling                                                   |
| `src/context/DeferredPaymentProviders.tsx`, `src/context/PaymentProviders.tsx`, `src/context/AppProviders.tsx`                               | Deferred loading with retained financial recovery state                                  |
| `src/context/AuthProvider.tsx`, `src/pages/AuthPage.tsx`, `src/utils/auth-errors.ts`, `src/schemas/identifiers.ts`, `src/schemas/account.ts` | On-demand auth transport and lean shared UUID contract                                   |
| `src/pages/TransferPage.tsx`, `src/pages/FundingPage.tsx`                                                                                    | Review/edit focus and active-step semantics                                              |
| `src/test/accessibility.test.tsx`, `src/test/robustness.test.tsx`                                                                            | Automated audit, contrast, focus, error recovery and lazy-provider isolation regressions |
| `scripts/bundle-report.mjs`, `vite.config.ts`                                                                                                | Production manifest and deduplicated graph measurements                                  |
| `scripts/auth-integration.py`                                                                                                                | Optional isolated manual browser-review mode                                             |
| `package.json`, `package-lock.json`                                                                                                          | axe-core development dependency                                                          |
| `README.md`, `docs/milestone-5.8-review.md`                                                                                                  | Results, measurements and outstanding manual checks                                      |

## Remaining limitations

In-memory JWTs and confirmed financial payloads are intentionally lost on full reload.
Only unresolved boolean markers persist; missing recovery details continue to block
unsafe replacement requests. No cross-tab recovery, background recovery worker, refresh
tokens, new endpoints or server-side revocation were added. Exact bigint monetary
handling, backend authorization and database idempotency remain authoritative. Kafka,
fraud detection and additional business features remain outside this milestone.

## Follow-up in Milestone 5.9

[Milestone 5.9](milestone-5.9-review.md) adds real authenticated cross-browser, rendered
contrast, touch-emulation and native Chromium zoom checks, superseding the browser-access
limitations recorded above. Screen-reader and physical-device verification remain manual.
