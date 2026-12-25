# Monitoring, observability and security gates — milestone 9.6

## Scope and boundaries

This opt-in local stack reuses Spring Boot Actuator/Micrometer and existing pipeline
telemetry. It adds Prometheus, a minimal Grafana image and bounded Python process metrics.
There is no Kubernetes operator, log store, tracing collector, Alertmanager, MLflow runtime,
new payment execution path or asynchronous admission change. Use a NEW Compose project;
never apply bootstrap/grant/volume changes to development data. Production TLS, alerting,
backup/paired restore and HA/load qualification remain later operating/final-review work.

## Start an isolated local stack

Use the [container setup](containers-and-ci.md) for the four financial/JWT file secrets and
`.env.container`. Add two independent random secrets outside Git. Example (prints no values):

```sh
python3 - <<'PY_SECRET'
from pathlib import Path
import secrets
folder=Path.home()/'.securepay-monitoring-secrets'
folder.mkdir(mode=0o700,exist_ok=False)
for name in ('metrics-token','grafana-password'):
    path=folder/name
    path.write_text(secrets.token_urlsafe(32))
    path.chmod(0o644)
PY_SECRET
```

The protected parent is 0700; file-backed Compose mounts must be readable by the selected
non-root container UIDs. Keep the two paths in the ignored env file, not credential contents:

```dotenv
METRICS_SCRAPE_TOKEN_FILE=/absolute/private/path/metrics-token
GRAFANA_ADMIN_PASSWORD_FILE=/absolute/private/path/grafana-password
GRAFANA_PORT=3000
```

From the root:

```sh
docker compose --env-file .env.container -p securepay-monitor-demo -f compose.yaml -f compose.container.yaml -f compose.monitoring.yaml --profile monitoring build backend frontend prometheus grafana
docker compose --env-file .env.container -p securepay-monitor-demo -f compose.yaml -f compose.container.yaml -f compose.monitoring.yaml --profile monitoring up -d --wait frontend prometheus grafana
```

Grafana binds **127.0.0.1:3000**, has anonymous access/signup disabled, and uses username
`monitor` with the separately generated password file. Its datasource and three dashboards
are provisioned read-only under the SecurePay folder. No production statistics are fabricated.
Only the Prometheus datasource is supported: the minimal Grafana image applies Alpine
security updates and removes unused bundled cloud, SQL and tracing datasource binaries.
The Prometheus datasource binary is rebuilt from pinned upstream source with a patched Go
toolchain, so compose allows that one unsigned plugin ID (see the 9.7 decision below).
Default plugin downloads are disabled. Existing app/DB ports and services remain unchanged.

Prometheus has no host port, uses an internal monitoring network, stores at most seven days/
512 MB in its project volume, and has admin mutation/lifecycle APIs disabled by default.
Grafana has a project-scoped persistent volume and a separate UI bridge so its authenticated
loopback port can be reached without publishing the internal scrape network. Both drop capabilities, run non-root with
read-only rootfs and bounded tmpfs/memory/PIDs. Backend and optional fraud service join that
network; databases/Kafka do not gain monitoring network access. No Docker socket is mounted.

For fraud scraping, separately use the existing `fraud` profile, approved read-only artifacts,
risk secrets and explicit topic provisioning procedure. This does not seed a backend policy
or enable `TRANSFER_ASYNC_ENABLED`. If the optional fraud service is absent, its target is
DOWN/empty by design; do not infer a production outage or invent a healthy value. The
ordinary app remains synchronous. Remote access requires a reviewed TLS/auth configuration;
the loopback HTTP stack is not deployment approval. Do not expose Prometheus publicly.

## Metrics and credentials

| Source                                 | Endpoint               | Access                                                                      |
| -------------------------------------- | ---------------------- | --------------------------------------------------------------------------- |
| Backend (monitoring disabled, default) | `/actuator/prometheus` | Existing eligible ADMIN JWT authorization                                   |
| Backend (overlay enabled)              | `/actuator/prometheus` | GET only, dedicated file-backed Bearer scrape token; other credentials fail |
| Fraud (disabled, default)              | `/metrics` absent      | Health/readiness-only default routes retained                               |
| Fraud (overlay enabled)                | `/metrics`             | GET only, same dedicated file-backed Bearer scrape token                    |
| Grafana                                | Loopback UI/API        | Separate password, no application JWT/admin authority                       |

The scrape token is not a user session, refresh token or financial API credential. It cannot
read accounts or other Actuator endpoints. Files are read at startup; rotate and restart the
owned services together. Missing/invalid enabled credentials fail closed. Only Prometheus and
the two target processes mount the scrape token; Grafana does not need it. Nginx continues to
reject public `/actuator/` proxy access. `/health` and `/ready` stay minimal and contain no
model metadata or sensitive values. No metrics response contains money, customers, account/
payment IDs, idempotency keys, probabilities, thresholds or model digests.

| Meters                                                                                     | Meaning                                                                                   |
| ------------------------------------------------------------------------------------------ | ----------------------------------------------------------------------------------------- |
| JVM, process, HTTP, HikariCP                                                               | Existing Micrometer instrumentation; HTTP latency SLO buckets 100 ms / 500 ms / 1 s / 5 s |
| `securepay_application_ready`                                                              | Boot lifecycle readiness, not proof of database/business eligibility                      |
| `securepay_pipeline_snapshot_available`                                                    | Cached DB aggregate sample freshness; zero means counts may be stale                      |
| `securepay_payments_records{type,state}`                                                   | Current committed payment-state counts, not a financial counter                           |
| `securepay_fraud_reviews_records{state}`                                                   | PENDING/APPROVED/REJECTED canonical reviews; approval is not financial completion         |
| `securepay_pipeline_events_total`, processing timers, outbox/retry/inbox/quarantine gauges | Existing bounded backend event pipeline/recovery instrumentation                          |
| `securepay_kafka_available`                                                                | Cached backend broker probe: 0 disabled/unknown, -1 unavailable, 1 available              |
| `securepay_fraud_inference_total{outcome}`, inference histogram                            | Attempt counts/latency, including warmup; not unique payments                             |
| `securepay_fraud_kafka_records_total{outcome}`, processing histogram                       | Acknowledged only after confirmed explicit offset commit; interrupted/failed/DLQ separate |
| `securepay_fraud_recovery_events_total{phase,outcome}`                                     | Recovery observations, never a replacement for durable budgets or deduplication           |
| `securepay_fraud_ready`, `securepay_fraud_kafka_ready`                                     | Current trusted predictor / required worker readiness                                     |

All labels have fixed vocabularies. IDs exist only in protected structured logs, never metric
labels. Prometheus scrapes every 15 seconds with a five-second timeout; DB aggregates are
sampled every 15 seconds separately from scrape handling and do no financial writes/locks.
Counts can briefly differ across concurrent samples and are not an accounting reconciliation.
Full-table grouped counts are proportionate to this portfolio; large-scale tuning is deferred.
Inference/process counters reset on restart. Dashboard rates/histogram estimates may be empty
for idle/disabled services, and p95 is approximate. Use the existing ledger/audit for truth.

## Structured logging and correlation

The backend console formatter and fraud JSON formatter use explicit allowlists. They omit
arbitrary log messages, arguments, URLs/query strings, payloads, exception messages/stack traces,
SQL values, tokens and credentials. This deliberately reduces third-party diagnostic text;
use safe operation/error codes, health and metrics for first-line investigation. Python retains
only fixed lifecycle messages for startup/shutdown. No additional log collector is installed.

HTTP responses return `X-Correlation-ID`: an existing canonical UUID header is accepted,
otherwise a new UUID is generated. Backend logs retain `request_id`; payment posting and
outbox/result processing scope `correlation_id` to the existing payment UUID. Kafka request/
result keys already use that identity and Python record processing restores context after each
record. No event schema/bytes or idempotency behavior changes, and headers do not authorize
or deduplicate payments. Invalid input without a validated payment UUID gets no fabricated
payment correlation. Never attach credentials/customer details to correlation fields.

## Gate adjustment and remaining blockers

The [reviewed exceptions](security-exceptions.md) cover only the 53 unfixed HIGH Debian
fraud package/advisory matches per architecture, with exact versions and a **22 January 2027**
expiry. Sixteen official Debian advisories were reviewed against verified runtime prerequisites.
All findings remain in reports. CRITICAL, newly fixable HIGH and every unreviewed finding
always block, regardless of exception selectors. Scope/architecture/version/severity changes
require new review; expiry is not auto-extended.

CI publication now additionally depends on `monitoring-security`: both architectures of the
actually built Prometheus and minimal Grafana images are scanned. These images
receive **no exceptions**. Local scans identified fixable Go dependencies in monitoring release
images; publication must remain blocked until reviewed upstream patched builds are selected.
The minimal Grafana build applies available OS fixes and removes unused vulnerable plugin
binaries; the required Prometheus datasource may still need an upstream update. Do not disable
the job, ignore fixed versions or expand fraud exceptions to monitoring components.

## Targeted verification and operating checks

```sh
# Select existing prebuilt app images or add --build; creates private disposable resources only.
BACKEND_IMAGE=securepay-backend:local FRONTEND_IMAGE=securepay-frontend:local FRAUD_IMAGE=securepay-fraud:local python3 infrastructure/verify-containers.py --monitoring
python3 ai-service/docker/verify-container.py
python -m unittest discover -s infrastructure/tests -v
```

The monitoring verifier checks actual protected scrapes, datasource/dashboard provisioning,
committed payment aggregates, a real trusted-model runtime and credential isolation, while
reusing registration/funding/transfers and zero-discrepancy financial smoke checks. The fraud
harness verifies real Kafka delivery, replay/restart and crash recovery and exception footprint
assertions. Never point either at development data. Keep generated reports/credentials/images
outside Git; clean only the task-owned project, networks and volumes.

No full regression, model training, Rahti deployment or live async activation is part of 9.6.
Hosted GitHub/CodeQL/GHCR execution, visual browser review of dashboards, production alert routing,
TLS/HA/load and paired financial-risk restore remain unverified/deferred to explicit later work.

## Recorded local evidence — 23 December 2026

- 50 distinct targeted Java tests pass (new machine scrape, default ADMIN authorization,
  aggregate sampling, logging/correlation and affected posting/publisher behavior). The eight
  most directly affected tests were repeated after the final readiness change and also pass;
  they are not added again to the distinct count.
- 184 targeted Python tests and 33 infrastructure/gate/configuration tests pass. Actionlint,
  documentation formatting/links, final source/dependency/secret and config scans pass.
- Final native ARM64 fraud image: 0 CRITICAL, 53 HIGH, all 53 matched to exact temporary
  reviewed exceptions; no fixable finding is excepted. The model/metadata and ML dependency
  pins remain unchanged. Current instrumented AMD64 image and hosted matrix scans remain
  GitHub verification, not a local success claim; earlier 9.5 dual-architecture evidence is historical.
- Real-model Kafka/PostgreSQL container verification passes: two durable assessments, final
  input offset three, exact restart replay, crash-before-publication recovery, invalid-digest
  rejection, non-root controls, structured shutdown and exception footprint assertions.
- The full-stack monitoring smoke passes with real-model readiness: both protected scrape
  targets up, three dashboard/datasource APIs verified, committed payment aggregate equals
  two completed payments, API/scrape credential isolation and Nginx management-route denial.
  Funding/transfer replay reconciles two balanced journals, four entries and two outbox events
  with zero discrepancies. Admission remains SYNCHRONOUS in the disposable financial database.
- Initial unsupported Prometheus boolean flags were removed (disabled defaults retained), and
  the UI/standalone-test ingress bridge was separated from the internal scrape network. The
  final smoke verifies these confirmed integration fixes; no development stack was modified.

### Monitoring image remediation — 9.7, 25 December 2026

The 9.6 images had 12 (Prometheus) and 6 (Grafana datasource) fixable HIGH matches, all in Go
binaries. Newer upstream releases (Prometheus 3.17.0, Grafana 13.4.1) still carried fixable
findings on that date, so both are now built from pinned source commits with Go 1.27.5:

| Image      | Source kept at                                   | Module changes                               |
| ---------- | ------------------------------------------------ | -------------------------------------------- |
| Prometheus | 3.13.7 (`8d4afb1d`) on distroless static         | x/net 0.64.0, go-openapi/swag/yamlutils 0.27.1 |
| Grafana    | 13.3.4; datasource plugin 13.3.2 (`6448787d`)    | x/net 0.64.0                                 |

All four images (two components, AMD64 and ARM64) pass the gate with no HIGH or CRITICAL
findings and no exceptions.

**Trade-off, approved by the maintainer on 25 December 2026.** This replaces the 9.6 rule
against unsigned plugins. A rebuilt binary cannot carry Grafana's signature, so the signature
manifest is removed and `GF_PLUGINS_ALLOW_LOADING_UNSIGNED_PLUGINS=prometheus` allows exactly
that ID. Integrity now rests on the pinned source commit, Go module checksums, the pinned base
digests, a read-only root filesystem and the image gate, not on Grafana's signature. A
contract test rejects widening the allow-list.

Other consequences:

- The Prometheus web UI is not embedded. Grafana uses the HTTP API; Prometheus has no host port.
- `-buildvcs=false` avoids a source-build pseudo-version that the scanner matched against
  CVE-2026-42154, which is fixed in releases older than 3.13.7.
- Neither rebuilt image is published to GHCR; a deployment that wants monitoring builds them.
- Return to official signed images once they pass the gate: restore the pinned `image:` and
  signature checking, and delete the build stages. Dependabot does not update the pinned
  source commits or `go get` versions, so check these when rebuilding.
