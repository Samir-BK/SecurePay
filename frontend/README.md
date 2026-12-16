# SecurePay frontend — Phase 5, Milestone 5.2

React/TypeScript/Vite application foundation with a navy banking design system,
responsive authentication/customer/admin layouts, and nested placeholder routes.
Authentication, dashboard data, forms, financial actions and API integration are not
implemented. All routes, including admin routes, are public interface previews;
layout separation is not an authorization boundary. The backend and Docker
configuration are unchanged.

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
No request is made just by loading the placeholder pages.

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

Axios has the validated base URL, a 10-second timeout, JSON Accept header and no
credentials/interceptors. TanStack Query is provided at application level, with a
30-second query stale time and mutation retries disabled. There are no business API
calls, token storage, auth context, or authentication behavior yet.

## Folder structure

```text
src/
  api/          # Axios transport configuration
  assets/       # Local SVG branding
  components/   # Branding, navigation, headers, status/loading/empty/error states
  config/       # Validated environment and QueryClient factory
  context/      # Material UI and QueryClient providers
  hooks/        # Typed RHF/Zod adapter and page-title hook
  layouts/      # Auth, customer, admin and shared responsive workspace shell
  pages/        # Workspace/auth placeholders and not-found page
  routes/       # Central lazy-loaded React Router route tree
  schemas/      # Zod schemas and environment regression tests
  theme/        # Material UI theme and system typography
  types/        # Strict Vite environment type declarations
  utils/        # Reserved utility layer (.gitkeep until needed)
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
only: no actual auth or financial forms have been implemented.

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
45 tests cover nested routes, redirects, not-found navigation, active links, desktop /
mobile layouts, drawer focus containment and restoration, Escape handling, keyboard
navigation, shared states/status labels, environment validation, and the RHF/Zod adapter. No backend server or development database is used.
Run lint, typecheck, test, build and format:check before committing. Generated dist,
node_modules, coverage, logs and TypeScript build metadata are not committed.

## Design system and routes

The theme uses dark navy navigation, a light content canvas, teal accents, semantic
status colors, system typography and an 8px spacing scale. Component defaults provide
consistent buttons, cards, chips, alerts and form outlines. Interactive elements have
visible focus styles; buttons/icon buttons have at least 44px touch targets. Reduced
motion preferences are respected. Status chips include readable labels, not just color.
Only the neutral Preview status is shown in the live placeholder layouts.

| Route                 | Layout / placeholder                                          |
| --------------------- | ------------------------------------------------------------- |
| `/`                   | Redirect to `/dashboard`                                      |
| `/dashboard`          | Customer dashboard                                            |
| `/accounts`           | Customer accounts                                             |
| `/transfers`          | Customer transfers                                            |
| `/payments`           | Customer payments                                             |
| `/admin`              | Redirect to `/admin/dashboard`                                |
| `/admin/dashboard`    | Admin dashboard                                               |
| `/admin/funding`      | Simulated funding placeholder                                 |
| `/auth`               | Redirect to `/auth/login`                                     |
| `/auth/login`         | Sign-in placeholder                                           |
| `/auth/register`      | Registration placeholder                                      |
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
reusable. Error retry actions are supplied through callbacks; no errors or loading
states are connected to backend requests yet. Placeholder copy does not claim that
accounts are empty or show fabricated balances, transactions, users or statistics.

### Scope and review limitations

These routes have no authentication/role guards, token handling, API requests or
business logic. Sign-in/registration are navigation-only previews without inputs or
submission. Responsive keyboard behavior is covered in jsdom, but actual browsers,
assistive technologies and device-specific behavior still need manual review.
All Milestone 5.2 changes remain uncommitted for manual review on `feature/frontend`.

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
