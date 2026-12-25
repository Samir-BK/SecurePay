# Phase 9 completion — security hardening and DevOps

Verification date: **25 December 2026**, branch `feature/security-devops`, base commit `47586ee`
plus the uncommitted 9.7 changes. SecurePay is a simulated educational project; nothing here
certifies it for production use.

**Status:** milestones 9.1–9.7 are implemented and validated **locally**. Hosted GitHub Actions
has run but does not yet pass, and GHCR publication is unverified, so Phase 9 is not
release-complete. See [first hosted results](#first-hosted-results).

## Delivered

| Milestone | Result | Detail |
| --- | --- | --- |
| 9.1 | Threat model and requirements | [security architecture](security-architecture.md) |
| 9.2 | Durable sessions, refresh rotation, CSRF cookies (V11) | [sessions](authentication-sessions.md) |
| 9.3 | Rate limits, strict input, runtime DB role, admin CLI (V12) | [API and deployment](api-security-and-deployment.md) |
| 9.4 | Hardened images and CI | [containers and CI](containers-and-ci.md) |
| 9.5 | CodeQL, Trivy, Dependabot, SBOM gates | [scanning](security-scanning.md) |
| 9.6 | Opt-in Prometheus and Grafana, redacted logs | [monitoring](monitoring-and-observability.md) |
| 9.7 | Full regression, monitoring image remediation | this document |

## Regression results

| Suite | Passed | Notes |
| --- | ---: | --- |
| Java backend (`mvnw clean verify`) | 736 | One run, no failures, errors or skips |
| React unit/component | 391 | Lint, typecheck, format and build also pass |
| Python fraud service | 334 | 304 default plus 30 `-m integration` |
| Offline ML | 26 | Synthetic fixtures only |
| Real HTTP integration | 6 | |
| Browser, synchronous | 67 | Real backend and PostgreSQL |
| Browser, asynchronous | 45 | Real trusted model, Kafka, crash recovery |
| **Total** | **1,605** | Comparable to the Phase 8 total of 1,522 |
| Infrastructure contracts | 34 | Not part of that comparison |

The asynchronous harness passed its 26 reconciliation checks with zero discrepancies
(80 transfers and assessments, 104 journals, 208 entries, 98 audit records). The synchronous
suite and the container smoke test also reconciled with zero mismatches. Asynchronous admission
was enabled only in disposable databases. Model, metadata, notebooks, data and the MLflow
database have the same SHA-256 hashes before and after.

The container and monitoring smoke test ran the AMD64 backend, frontend and fraud images under
emulation on an ARM64 Mac, with natively built monitoring images.

## Defects found by the full run

All were in tests or test harnesses that predated 9.2/9.3. No application source changed.

- Logins without a CSRF token (two Java classes and the asynchronous browser fixtures).
- A test opening a new session for an already suspended user.
- Harnesses exceeding the new auth rate limit from one loopback address. Their disposable
  backends now set higher limits; application defaults are unchanged.
- A timing race in an outbox circuit-breaker test (100 ms cooldown).

## Security scan results

Trivy 0.77.0, local runs:

| Target | Blockers | Notes |
| --- | ---: | --- |
| Source dependencies and secrets | 0 | No findings |
| Configuration | 0 | One lower-severity finding |
| Python environments (fraud, ML) | 0 | 6 and 7 lower-severity findings |
| Backend image, AMD64 | 0 | No findings |
| Frontend image, AMD64 | 0 | One lower-severity finding |
| Fraud image, AMD64 | 0 | 53 unfixed HIGH under existing exact exceptions; 0 CRITICAL |
| Prometheus, AMD64 and ARM64 | 0 | No HIGH or CRITICAL, no exceptions |
| Grafana, AMD64 and ARM64 | 0 | No HIGH or CRITICAL, no exceptions |

The monitoring fix rebuilds two components from pinned source with a patched Go toolchain. It
allows one unsigned Grafana plugin, a trade-off the maintainer approved; see
[monitoring](monitoring-and-observability.md#monitoring-image-remediation--97-25-december-2026).
No exception was added and no gate was relaxed.

## Open before release

1. **Hosted CI is not green.** CodeQL cannot run while code scanning is unavailable on the private
   repository, so it has produced no accepted result and may report findings once it does.
2. **GHCR publication is unverified.** It only happens on a push to `main`.
3. **ARM64 backend, frontend and fraud images were not rescanned** in 9.7; CI scans them.
4. **Fraud exceptions expire 22 January 2027.** After that, scans and publication fail until
   the 53 findings are fixed or reviewed again.

## First hosted results

Pull request 6, commit `98acd9e`. Backend, frontend, fraud service, offline ML, all three
application image scans and the Grafana scan passed. Failures:

| Job | Cause | Response |
| --- | --- | --- |
| Containers, Prometheus scan | Runner disk full during source builds | Free unused toolchains first |
| Source security | Maven Central returned 429 to Trivy | Populate the Maven cache first |
| CodeQL (three languages) | Code scanning not enabled on a private repository | Maintainer decision |

The two workflow fixes are not verified until a hosted run passes. An earlier run on `47586ee`
had already failed in the backend, monitoring, source security and CodeQL jobs.

## Deployment prerequisites (Phase 10)

- Publish and pin AMD64 image digests; confirm the images run under OpenShift's arbitrary UID
  (not yet tested).
- Persistent PostgreSQL; separate migration and runtime roles; migrations run offline.
- Secrets mounted as files; trusted model and metadata mounted read-only with their digests.
- HTTPS routes, Secure cookies, exact allowed origins, same-origin `/api` proxy.
- **Rate limits:** behind a proxy all visitors share one peer budget (default 20 auth requests
  per minute). Raise `API_AUTH_PER_MINUTE` and `API_REQUESTS_PER_MINUTE` for the topology.
- Kafka with authentication and TLS; live ACLs are unqualified.
- Monitoring is optional; its images are built from this repository, not published.
- Enabling asynchronous admission is a separate, explicit, one-way decision with an approved
  policy. It stays disabled by default.

## Known limitations

Process-local rate limiting; no HA, load or restore qualification; no manual screen-reader or
physical-device testing; dashboards not reviewed visually; existing databases need a reviewed
ownership rollout; ML results come from synthetic PaySim data.
