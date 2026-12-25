# Phase 9.4 — Container images and GitHub Actions

This milestone supplies buildable backend/frontend/fraud images, an isolated local Compose
application stack and CI with gated GHCR publication. It does not deploy to Rahti, enable
asynchronous admission, retrain/promote the verified model or qualify deployment. The later [9.5 security gates](security-scanning.md) extend this workflow.
Production-oriented images are not a claim that the local plaintext overlay qualifies a
production deployment. Existing development volumes, credentials and ports are not converted.

## Images

| Context       | Build                                                                                           | Runtime                                                                                                        |
| ------------- | ----------------------------------------------------------------------------------------------- | -------------------------------------------------------------------------------------------------------------- |
| `backend/`    | Java 21 JDK, existing Maven wrapper, cached public dependencies, tests handled separately by CI | Digest-pinned Temurin 21 Alpine JRE, UID/GID 10001, exec Java entrypoint, public minimal health probe          |
| `frontend/`   | Node 24.21.0 / npm ci / existing typechecked Vite production build                              | Digest-pinned maintained `nginx/nginx-unprivileged` Alpine image, UID/GID 101, no Node/development server      |
| `ai-service/` | Python 3.12.16 Trixie binary-wheel venv, pip check during build; runtime pip removed            | Existing non-root UID/GID 10001 slim runtime, readiness health check, one worker and bounded graceful shutdown |

Base digests are multi-architecture manifests. Java/static asset build stages use the native
build platform; runtime stages select the target architecture. Python dependency stages select
the target too, because wheels are architecture-specific. There is no forced amd64 setting
for normal local builds. `docker build --platform linux/amd64` supports amd64 artifacts on
ARM64 Docker Desktop; trusted CI publishes linux/amd64 and linux/arm64 manifests with QEMU.
Build caches contain dependencies/build outputs, not supplied runtime credentials/models.
Docker ignores exclude local environments, dependencies/build artifacts and common secret files.

The fraud image already met the multi-stage/non-root/readiness requirement; its trusted-model
loader, dependencies and entrypoint are preserved. No model or MLflow is baked into it. Operators
must mount the specifically approved model/metadata read-only and supply independent SHA-256
pins, version and threshold. `/health` remains live for diagnosis on configuration failure,
but `/ready` stays 503; absence of a model must not be interpreted as approval or healthy readiness.

## Local stack without development-data changes

Use Docker with Compose support for `!reset`/`!override` (Compose 2.24.4+; verified locally with
5.5.1) and a **new project/volume**. The unchanged base postgres port remains 5434 and Kafka
remains its original default port. The explicit overlay uses loopback 8081 for the frontend,
15434 for the isolated financial PostgreSQL and 19092 for optional Kafka host access.

From the repository root:

```sh
cp infrastructure/container.env.example .env.container
# Edit only paths/public image selections/ports in this ignored file.
# Generate four independent secrets outside Git; do not reuse existing development credentials.
docker compose --env-file .env.container -p securepay-app -f compose.yaml -f compose.container.yaml build backend frontend
docker compose --env-file .env.container -p securepay-app -f compose.yaml -f compose.container.yaml up -d --wait frontend
```

The four files are financial administrator, financial runtime, financial migrator and the
Base64 encoding of exactly 32 random JWT bytes. Use a protected parent directory (0700),
read-only mounts and file permissions that the selected non-root container users can read.
Compose file-backed secret UID/GID/mode remapping is not portable across local engines;
for local verification the private 0700 parent contains 0644 files so container readers work.
No content is put into the env example or build args. Do not copy secret files into a build
context, enable shell tracing or print rendered Compose config into public logs.

The first-volume PostgreSQL initializer reuses `backend/scripts/provision-database.sql` to
create distinct NOSUPERUSER runtime/migrator roles and the migrator-owned financial database.
The offline one-shot migrator joins the PostgreSQL network namespace and uses 127.0.0.1 for
explicitly local plaintext bootstrap. It applies the existing forward migrations and restricted
grants before the backend can become healthy. Only the migrator mounts its password; the
backend mounts only runtime/JWT secrets. Runtime cannot create/promote administrators or
alter/drop ledger/audit schema. Existing applied V1–V12 and fraud gates are preserved.

The `container-local` Spring profile disables runtime Flyway, validates the restricted role,
rejects migration credentials and allows only loopback browser origins. It cannot be combined
with `deployment` to bypass TLS requirements. Local HTTP cookies are deliberately Secure=false
only under the existing loopback restriction. This is not a remote deployment profile.
Containers drop capabilities, use no-new-privileges/read-only filesystems and bounded tmpfs;
backend/frontend have memory/PID limits and graceful stop windows. Database storage is a
project-scoped named volume. Never point this bootstrap at an existing development volume or
use `down --volumes` on a project whose data should be retained. Existing installations require
the reviewed ownership/backup procedure in the [9.3 guide](api-security-and-deployment.md).

Create an administrator explicitly, using protected JSON stdin as documented in 9.3:

```sh
docker compose --env-file .env.container -p securepay-app -f compose.yaml -f compose.container.yaml run --rm -T migrate provision-admin < /private/path/admin-input.json
```

Open `http://localhost:8081` (or the chosen loopback port). The supplied application stack
works synchronously without Kafka/fraud running. The existing opt-in `fraud` profile is retained;
select a versioned FRAUD_IMAGE, approved read-only artifacts/pins, risk secrets and the existing
topic-provisioning procedure before using it. It does not authorize or enable Java async cutover.

## Frontend serving and transport boundary

The image serves only built Vite assets with `VITE_API_BASE_URL=/api`. Nginx keeps `/api/`
paths intact, forwards authentication/CSRF/Set-Cookie and uses Docker DNS for backend recreation.
SPA deep links fall back to index.html; missing hashed assets and API paths never become a
successful SPA response. Hashed assets receive immutable caching, index is non-cacheable,
API no-store headers remain intact, and private Actuator routes are not proxied publicly.
The CSP supports MUI inline styles without allowing inline scripts; referrer/permissions/
nosniff/frame headers also apply to index/deep links. No password/token query/access logging
or browser credentials in VITE variables are introduced. Forwarded identity headers are
cleared; backend socket-peer budgets therefore aggregate proxy users, as documented in 9.3.

For remote production use the strict `deployment` backend profile, verified PostgreSQL TLS,
HTTPS/Secure cookies and actual restricted roles. Supply approved ingress/certificates and
an operator-reviewed Nginx TLS configuration/upstream CA (when backend TLS is enabled).
The supplied loopback HTTP proxy/overlay is a local validation convenience, not that deployment.
No Rahti routes, cluster manifests, certificate authority, external gateway or orchestration
platform is installed. Real TLS/ACL/ingress/load/recovery qualification remains a release gate.

## CI and versioned GHCR publication

`.github/workflows/ci.yml` runs parallel Java, React, fraud Python, offline ML and container
jobs for PRs, pushes to main/feature branches, and explicit manual validation. Java uses the
Maven wrapper/Java 21; React uses .nvmrc, npm ci, lint/typecheck/format/tests/build; ordinary
fraud unit tests use pinned dev requirements; ML uses the lean pinned requirements-ci.txt and
synthetic pipeline tests rather than notebooks/user data. Maven/npm/pip caches are configured.
The container job checks the contracts and runs the disposable smoke using `--synthetic-model`.
No verified artifact is needed in a fresh checkout. That model is a test-only readiness fixture,
never a runtime seed/policy, production model retrain or fraud approval path.

All external actions are pinned to full commit SHAs resolved from their official repositories;
checkout never persists credentials. Global GITHUB_TOKEN authority is contents:read. There
is no pull_request_target execution, deployment credential, PAT or model-secret dependency.
Only the publish job has packages:write, and it requires successful completion of **all nine**
validation/security job groups plus a non-fork push to refs/heads/main. Feature/PR/manual runs cannot publish
under this workflow. Main publication is not cancelled by subsequent pushes. Maintainers
must protect main/review workflow changes and confirm repository/org GHCR package policy.

Publication creates `ghcr.io/<lowercase-owner>/<lowercase-repository>-backend`, `-frontend`
and `-fraud`. Milestone 9.5 now gates all six architecture-specific images with Trivy and
CycloneDX SBOMs, then publishes those exact hash-bound archives without rebuilding. Tags are
`sha-<commit>` and `build-<run>-<attempt>` manifests plus architecture-specific variants.
CodeQL/source/resolved Python gates must also pass; no PR job authenticates to GHCR. Prefer
verified manifest digests for deployment. SBOMs are CI artifacts, not signed registry
attestations. See [policy and unresolved release blockers](security-scanning.md). No registry
publication or hosted workflow run is claimed from local validation.

## Validation and confirmed fix

Reproduce focused infrastructure checks from the root:

```sh
python -m pip install -r infrastructure/requirements-ci.txt
python -m unittest discover -s infrastructure/tests -v
python infrastructure/verify-containers.py --build --synthetic-model
# With the existing explicitly approved local artifact available:
python infrastructure/verify-containers.py --build
```

The verifier generates a unique project, unused ports and private disposable credentials,
creates only its own volumes/containers, exercises registration/login/account creation,
CLI admin creation, funding, transfers/replay, ownership/history and refresh/logout, checks
2 balanced journals/4 entries/2 outbox events with zero mismatches, and verifies valid fraud
readiness versus missing-model 503. It cleans only its owned resources and checks artifact
hashes remain unchanged. Without --build, select prebuilt tags through BACKEND_IMAGE,
FRONTEND_IMAGE and FRAUD_IMAGE. It never uses repository .env or touches development data.

The real restricted-role HTTP smoke exposed a confirmed 9.3 integration gap: Hibernate's
ordinary bank-account UPDATE included unchanged status despite only balance/version/timestamp
grants. BankAccount now uses DynamicUpdate, preserving restrictive grants and optimistic
versions rather than granting account-status edits. The container smoke is its regression check.
Existing bank persistence/concurrency tests and new local-profile barriers are also targeted.

Observed results: all three images built for native ARM64 and target AMD64; AMD64 Java/Nginx/fraud
imports passed. Both verified-model and fresh-checkout synthetic-model container smokes passed,
including same-origin session/cookie behavior, role-separated migrations, funding/transfer replay,
zero-discrepancy reconciliation and missing-model readiness 503. **36 targeted backend tests**
(13 security configuration + 23 account persistence/locking), **5 infrastructure contract tests**,
**1 selected offline ML test** (25 intentionally deselected), actionlint **1.7.12**, dependency
compatibility checks, Python syntax, documentation formatting/links and Git diff checks passed.
Native ARM64 image sizes observed: backend 156.2 MB, frontend 26.2 MB, fraud 170.6 MB (decimal).
The ML smoke uses a private cache; an initial unwritable repository-cache warning was resolved
by setting a task-owned cache location, not by suppressing warnings. Existing broader Phase 8/9 results remain historical.
No full regression was repeated; cross-stack/browser/security-scanner completion remains
later Phase 9 work. Remote GitHub execution, GHCR push and live deployment await the authorized
main-branch workflow/operations. Local image and workflow evidence does not establish those.

References: [Docker Compose merging](https://docs.docker.com/reference/compose-file/merge/),
[GitHub Actions secure use](https://docs.github.com/en/actions/reference/security/secure-use),
[maintained unprivileged Nginx image](https://hub.docker.com/r/nginx/nginx-unprivileged).

The [9.5 fraud-image follow-up](fraud-container-security.md) updates the Python base and
verifies both architectures against the trusted model. There are no CRITICAL findings, but
53 unfixed HIGH findings still gate publication. Runtime installers are absent; dependency
changes require an image rebuild. Existing model verification and async defaults remain intact.

## Optional monitoring overlay

[9.6 operations](monitoring-and-observability.md) adds the internal Prometheus and minimal
Grafana overlay without changing the existing base stack. Its image-security matrix also
gates publication. Existing fraud HIGH findings now require the exact, expiring reviewed
policy; CRITICAL/fixable HIGH are never excepted. Earlier validation counts are historical.
