# Administrator fraud reviews — Phase 8.5

**Completed through Phase 8:** this guide retains the 8.5 implementation details and
historical 361-test checkpoint below. Final 8.7 evidence is 385 frontend tests and 45
real-model review-browser cases (plus 57 synchronous cases), including real contrast,
keyboard/focus, emulated touch and uncertain-outcome/session isolation. See
[Phase 8 completion](../../docs/phase-8-completion.md) and
[financial/browser evidence](../../docs/phase-8-integration-review.md). Manual screen-reader
and physical-device qualification remain open; no suites rerun for finalization.

The frontend consumes the [Phase 8.4 API contract](../../docs/fraud-review-api.md).
There are no new backend commands, financial gates, migrations or admission flags.
Asynchronous admission remains disabled by default. Screens load real API responses;
example data exists only in automated test fixtures.

## Routes and data

All routes are nested under the existing authenticated ADMIN guard and admin layout:

| Route                      | Purpose                                                                    | API                                                                       |
| -------------------------- | -------------------------------------------------------------------------- | ------------------------------------------------------------------------- |
| `/admin/fraud-reviews`     | Review queue, supported filters, pagination, manual refresh                | GET `/api/admin/fraud-reviews`                                            |
| `/admin/fraud-reviews/:id` | Investigation, confirmation dialogs, original-intent retry, current status | GET details and POST approve/reject under `/api/admin/fraud-reviews/{id}` |
| `/admin/audit-logs`        | Canonical review audit history and supported filters                       | GET `/api/admin/audit-logs`                                               |

Navigation includes Fraud reviews and Audit history. Investigation links correlate audit
history using `?reviewId=UUID` and link to the existing administrator payment details route.
Invalid route/filter UUIDs are rejected before an API request. Frontend guards improve
navigation; the backend's current ACTIVE/ADMIN checks are the authorization boundary.
No reviewer or actor identity is supplied in decision bodies.

Review filters: status, payment UUID, reviewer UUID and inclusive/exclusive creation bounds.
Audit filters: review/payment/actor UUIDs, action and inclusive/exclusive recorded bounds.
Date fields accept ISO-8601 instants with timezone, within UTC years 0001–9999. The client
compares range order with exact fractional seconds (up to nine decimal places), including
timezone offsets; the server remains authoritative at PostgreSQL timestamp precision. Only these supported filters are sent; no search, score
filter, customer lookup or arbitrary sorting is invented.

Pages default to 20 with 10/20/50/100 size choices. Applying/clearing filters or changing
size resets to page zero. The server orders timestamp DESC, UUID DESC. Offset pagination
can shift as the queue changes; refresh or restart from the first page when reconciling.
No platform-wide statistics are inferred from one page.

## Status meanings and investigation

The UI deliberately shows three separate concepts:

- **Review** PENDING/APPROVED/REJECTED is the independent, irreversible human decision.
- **Execution** READY/RUNNING/HELD/DONE is the durable posting/recovery intent.
- **Payment** PENDING/COMPLETED/REJECTED is the financial lifecycle.

APPROVED is permission to attempt posting, not proof of completion. DONE can accompany
a rejected payment. A later insufficient-funds rejection never rewrites the original
review approval. Only the payment's COMPLETED status indicates a completed posting.
Known non-reviewable workflow holds disable new decision buttons; backend eligibility,
funds, policy and deadline checks remain authoritative.

Investigation shows the original ML REVIEW_REQUIRED outcome, probability, historical
threshold, model/policy version, schema version, correlation UUIDs, assessment timing and
pre-execution balance snapshots. Missing legacy evidence is labelled unavailable, never
substituted with zero or the current policy threshold. It also shows the safe payment
summary, final justification/reviewer/time and execution attempts/schedule/application time.
A null execution means no V10 execution intent, including historical metadata-only decisions.
Nothing in the UI manufactures one.

Responses use lossless-json before Zod validation. Money becomes bigint cents using the
shared monetary utilities and is formatted without Number conversion. Probability and
threshold percentages use exact decimal strings/bigint scaling without floating-point
rounding. The response schema validates correlation between review/payment/assessment
and execution metadata and rejects malformed/unsupported response versions.

## Confirmation, idempotency and uncertainty

Both confirmation dialogs identify the review, payment and exact amount. They require a
justification using React Hook Form and Zod, explicitly warn that the decision is
irreversible and describe approval versus financial completion. Normalization matches
Java String.strip(), including its NBSP exclusion, and the 2,000 UTF-16-unit limit is
checked after normalization. Internal whitespace/case are preserved. Dialogs cannot be
closed using Escape/backdrop while submission is active; input errors focus the field.

The review API has no new Idempotency-Key contract. Its identity is the review UUID,
action, authenticated administrator and normalized justification. `ReviewDecisionProvider`
retains that confirmed tuple in actor-scoped memory. A synchronous per-review lock and
disabled controls prevent duplicate submissions. Financial POSTs have no automatic retry.
An explicit uncertain-outcome retry resends the original tuple, never a new action/reason.
A confirmed replay is handled as the same decision; approval can still return PENDING.

Network errors, 503s, session loss and invalid/mismatched responses are uncertain: approval
may have committed before the response failed. Refreshing details, viewing audit history
or navigating away **does not clear** the original warning or replace the intent. A 409
stops retries and directs investigation; denied/invalid/unavailable operations require
reconciliation rather than a replacement submission. Backend error details are not echoed.

Confirmed intent metadata remains only in memory through navigation and original-actor
re-login. Another administrator cannot read it or retry it. Per-actor/per-review boolean
markers in sessionStorage contain no justification, token or response body. Reload loses
the retry payload: if its marker remains, new decisions for that review are blocked and
the UI requests reconciliation with the original administrator. It cannot reconstruct the
original justification or offer a reset/redrive. Browser storage is optional and cannot
provide recovery guarantees if disabled/cleared; retain operational evidence outside the
browser and reconcile before repeating an uncertain operation. No automatic financial
retry or backend hold clearing is introduced.

## Cache and session boundaries

Review/list/detail/audit query keys include the administrator UUID, resource identity,
filters and page. Reads use AbortSignal, zero stale time, no previous-page placeholder,
no persistence and immediate garbage collection when unused. The existing AuthProvider
cancels private queries and clears query/mutation caches on logout/session changes.
Decision callbacks invalidate review/audit and administrator payment keys only while the
original user object is still the active session. Stale callbacks cannot populate or
invalidate another session's query data. Original intent metadata is separately private
to its actor, not held in a shared mutation cache.

The investigation polls GET every five seconds only while payment PENDING has READY or
RUNNING execution; it stops for HELD/terminal/no-intent states. Window focus and explicit
refresh can re-read status. Polling and invalidation never submit a decision. Successful
API responses are already `Cache-Control: no-store`; no private data is persisted by
TanStack Query.

## Accessibility and responsive behavior

Cards avoid wide tables and wrap long UUIDs, correlation values and justifications.
Forms/actions stack on narrow viewports; shared responsive navigation and pagination are
retained. Labels, linked validation messages, loading/empty/error states, polite decision
announcements, autofocus, validation focus and cancellable idle dialogs support keyboard
use. Justifications render as plain React text, never HTML.

Automated axe checks cover mobile review/audit forms, investigation and confirmation.
JSDOM cannot establish actual visual geometry or contrast; color-contrast checks are not
claimed. Existing theme/navigation patterns are reused. New real-browser viewport, zoom,
touch and assistive-technology/screen-reader checks were not performed for this milestone.

## Implementation map

- `schemas/fraud-review.ts`: lossless DTO validation, correlation, filters, justification
  normalization and exact probability display.
- `api/fraud-reviews.ts`: authenticated Axios transport for the five existing endpoints.
- `config/review-keys.ts`, `hooks/useFraudReviews.ts`: owner-scoped query/cache/refresh rules.
- `context/ReviewDecisionProvider.tsx`, its context and `hooks/useReviewDecision.ts`:
  private original-intent state, duplicate lock, explicit retry, reload markers and invalidation.
- Shared review summary, filters, error and confirmation components plus three page modules:
  accessible rendering and route-specific investigation/dialog state.
- `App.tsx`, `routes/AppRoutes.tsx`, `config/navigation.ts`: persistent lightweight decision
  provider, lazy page routes and admin navigation. Submission transport remains deferred.
- `utils/transfer-errors.ts`: safe FRAUD_REVIEW_REJECTED payment message.
- New API, provider and page tests plus test-only fixtures: contract, session and UI regressions.

## Validation

From `frontend/`, using the preferred Node version in `.nvmrc`:

```sh
npm ci
npm run lint
npm run typecheck
npm test -- src/api/fraud-reviews.test.ts src/context/ReviewDecisionProvider.test.tsx src/pages/FraudReviews.test.tsx
npm test
npm run format:check
npm run build
```

**Verified 2026-12-21 UTC on Node 24.21.0:** all **361 tests in 25 files** passed,
including **49 new review tests** (17 API/schema, five provider/session and 27 page cases).
Lint with zero warnings, strict type checking, full frontend formatting and production
build passed. New pages remain lazy-loaded; the initial entry is **494.41 kB / 156.53 kB
gzip**, with no bundle warning suppressed. The full test run retains JSDOM's canvas
`getContext()` limitation warning; it is not evidence of visual-contrast coverage.

Regression evidence covers unsupported/malformed responses, legacy nulls, maximum monetary
precision, fractional-second filter ranges, malformed-date validation, select clearing,
real role guards, session/private-cache boundaries, duplicate locks, exact explicit retry,
conflicts, rejection versus ML evidence, pending/held execution, plain-text rendering,
mobile axe checks and keyboard focus before and after confirmation. The outcome message
receives focus after a confirmed attempt closes its dialog, since the originating command
button may now be disabled or absent.

Backend business code, Docker configuration, model artifacts and default admission are preserved. Existing
backend evidence is the Phase 8.4 650-test run, not a fresh backend run for this frontend
milestone. No new real-HTTP/full-stack/browser or Python-suite result is claimed here.
