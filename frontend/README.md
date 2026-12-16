# SecurePay frontend — Phase 5, Milestone 5.1

React/TypeScript/Vite application foundation. Only an initialization page, shared layout,
and a working not-found route are implemented. Authentication, dashboards, payment UI,
business queries/mutations, Kafka, and fraud functionality are outside this milestone.
The existing backend and Docker configuration are unchanged.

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
No request is made just by loading the initialization page.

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
  components/   # Shared presentational components
  config/       # Validated environment and QueryClient factory
  context/      # Material UI and QueryClient providers
  hooks/        # Typed React Hook Form/Zod adapter
  layouts/      # Shared application shell and route outlet
  pages/        # Initialization and not-found pages only
  routes/       # Central lazy-loaded React Router route tree
  schemas/      # Zod schemas and environment regression tests
  theme/        # Material UI theme and system typography
  types/        # Strict Vite environment type declarations
  utils/        # Reserved utility layer (.gitkeep until needed)
  test/         # Testing Library setup and cleanup
  App.tsx
  App.test.tsx
  main.tsx
```

Use the `@/` alias for imports from `src/`. Material UI uses Emotion and a shared theme;
Material Icons are imported by individual module. Pages load lazily with an accessible
loading fallback. Browser routing requires a production host SPA fallback to index.html.
No external font or image service is needed.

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
11 tests cover the application shell, not-found navigation, environment defaults /
validation, and the RHF/Zod adapter. No backend server or development database is used.
Run lint, typecheck, test, build and format:check before committing. Generated dist,
node_modules, coverage, logs and TypeScript build metadata are not committed.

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
