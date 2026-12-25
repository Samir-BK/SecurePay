# Automated security scanning and dependency management — 9.5

## Controls and trust boundary

The existing [CI workflow](../.github/workflows/ci.yml) now runs security checks on pull
requests, main/feature pushes, manual dispatch and a weekly schedule. No deployment or
asynchronous payment activation is introduced. Existing tests remain required.

| Check                        | Coverage                                                                                                                      | Gate                                                                                             |
| ---------------------------- | ----------------------------------------------------------------------------------------------------------------------------- | ------------------------------------------------------------------------------------------------ |
| CodeQL v4, security-extended | Java/Kotlin (Java 21 manual Maven compile), JavaScript/TypeScript, Python                                                     | HIGH/CRITICAL security-severity findings parsed from SARIF; failed/missing analysis fails closed |
| Trivy v0.77.0 source         | Maven, npm including dev dependencies, pinned Python requirements/CI/dev manifests, filesystem secrets                        | HIGH/CRITICAL vulnerabilities and every detected secret                                          |
| Trivy configuration          | Supported IaC/configuration, including the three Dockerfiles                                                                  | HIGH/CRITICAL failed checks                                                                      |
| Resolved Python scans        | Installed fraud and offline-ML CI environments, including transitive dependencies                                             | HIGH/CRITICAL vulnerabilities                                                                    |
| Trivy images                 | Exact backend/frontend/fraud Docker archives for AMD64 and ARM64, OS and installed libraries, image configuration and secrets | HIGH/CRITICAL vulnerabilities/configuration and every secret                                     |
| CycloneDX SBOM               | Each deployable image architecture                                                                                            | Required nonempty inventory bound to the scanned archive                                         |

Trivy binaries are version/checksum pinned in [trivy-toolchain.json](../infrastructure/security/trivy-toolchain.json).
Installation verifies those repository-controlled hashes; scanner/database/network failures
fail the job. Actions use full commit SHAs. CodeQL alert upload alone is not a gate:
[scan.py](../infrastructure/security/scan.py) independently evaluates SARIF, including
suppressed results. Only CodeQL receives security-events:write (and actions:read for private-repository workflow
metadata); only publication receives
packages:write. No pull_request_target, deployment secret or registry login is used in PR jobs.
GitHub code scanning availability/settings and required branch rules must be verified by the
maintainer (private repositories may require an eligible GitHub Code Security entitlement).

Source scans snapshot tracked and unignored new files. Git-ignored local datasets, credentials,
virtual environments and build outputs are not read; accidentally tracked secret files remain
in scope. Verified model artifacts/data are excluded, not modified. Python manifests with
nonstandard requirements names are explicitly included. Unpinned notebook requirements cannot
provide an exact resolved inventory; the pinned offline CI environment is scanned after install.
This does not qualify every arbitrary notebook environment. Trivy supports specific IaC formats;
its clean result is not a complete semantic audit of Compose, Kafka ACLs or deployed permissions.
Static infrastructure contract tests and disposable container checks remain complementary.

## Publication cannot rebuild past the gate

All nine prerequisite jobs must succeed: backend, frontend, fraud, offline-ml, containers,
source-security, codeql, image-security and monitoring-security (including their matrices). Only a non-fork push
to main can publish. Each image-security component builds both architectures, scans the
actual Docker archives and generates CycloneDX inventories. Sanitized findings/SBOM/binding
artifacts are retained for 14 days. Raw JSON may contain secret matches and is never uploaded
or printed; investigate it only in a private local/runner directory.

On trusted main pushes, passing archives and SHA-256 bindings are retained for one day.
Publication downloads this run's artifacts, verifies all six archive/summary/SBOM hashes,
commit/architecture identities and the current exception policy before registry login,
loads the images and checks their actual configuration IDs before the first push. It never
rebuilds. Registry tags include `sha-<commit>-<arch>` and `build-<run>-<attempt>-<arch>`;
combined manifests use `sha-<commit>` and `build-<run>-<attempt>`. No latest tag is emitted.
An interrupted registry push can leave partial tags; select a verified manifest digest for
deployment. These artifact bindings are workflow integrity evidence, not signed SLSA provenance
or a registry-attached SBOM attestation. Signing/long-term evidence retention remain debt.

Protect main, require the complete CI matrix, review changes to workflows/gates/exceptions and
restrict direct package publishing. Repository workflow logic cannot prevent an authorized
maintainer from changing it or independently pushing with external registry credentials.

## Finding policy and exceptions

CRITICAL and fixable HIGH findings always block. Unfixed HIGH findings block unless covered
by the exact reviewed fraud OS exceptions described below. Lower severities remain in
sanitized reports for prioritization. Secrets always block and cannot be excepted. There is
no ignore-unfixed flag or wildcard ignore. A dependency major upgrade is not an automatic
remediation; prefer compatible patch releases and verify affected behavior. Never retrain or
replace the verified model just to clear a scanner.

[exceptions.json](../infrastructure/security/exceptions.json) contains the [9.6 reviewed selectors](security-exceptions.md). Each
reviewed exception must contain exactly: tool (`trivy` only), kind (`vuln` only),
id, scope (`image/fraud/amd64` or `image/fraud/arm64`), target (`os/debian`), package, installed, severity (HIGH only), owner, reason (at least 40 characters), evidence
(HTTPS or docs/ reference), created and expires (ISO dates). Selectors match exactly, including
installed version and severity. No wildcard, CRITICAL/secret/fixable exception, future start, expired exception
or lifetime over 90 days is accepted. Use scopes from the sanitized report; OS targets are
stable `os/<distribution>` identifiers. Document applicability, compensating controls, upgrade
plan and owner; changing package/version/severity requires fresh review. An expired exception
blocks both new scans and publication. Do not copy secret matches into issues or documentation.

## Dependency updates

[Dependabot](../.github/dependabot.yml) checks Maven/backend, npm/frontend, pip/ai-service,
pip/ml, pip/infrastructure, the three Dockerfiles and GitHub Actions weekly. Compatible minor/
patch updates are grouped per manifest ecosystem; there is no auto-merge or blanket major/
security-update ignore. Review model serialization dependencies together and requalify the
trusted artifact before changing scikit-learn/numpy/joblib. The notebook's unpinned exploratory
requirements remain historical methodology; they are not a production lockfile. Full Python
transitive/hash locking remains debt. Scanner binaries require an explicit version/checksum
refresh using official release checksums; Dependabot does not update arbitrary JSON tools.
Digest-pinned bases receive same-distribution security package updates during builds. CI explicitly refreshes the named runtime stage with `--no-cache-filter runtime`; rebuild
regularly because a pinned base digest alone does not ensure current security patches.

## Reproduction

Run from the root, using a private scratch directory outside Git:

```sh
python -m pip install -r infrastructure/requirements-ci.txt
python -m unittest discover -s infrastructure/tests -v
SCAN_DIR=$(mktemp -d)
python infrastructure/security/scan.py install --dest "$SCAN_DIR/trivy"
python infrastructure/security/scan.py source --trivy "$SCAN_DIR/trivy" --cache "$SCAN_DIR/cache" --output "$SCAN_DIR/source"
# Build locally before exporting the exact image to scan:
docker buildx build --no-cache-filter runtime --platform linux/amd64 --load -t securepay-scan/backend:local backend
docker save --output "$SCAN_DIR/backend.tar" securepay-scan/backend:local
python infrastructure/security/scan.py image --trivy "$SCAN_DIR/trivy" --cache "$SCAN_DIR/cache" --archive "$SCAN_DIR/backend.tar" --component backend --arch amd64 --output "$SCAN_DIR/backend"
```

Repeat with frontend and fraud/ai-service, and ARM64 where supported. Use independent cache
directories for concurrent image scans (Trivy's filesystem cache is exclusively locked).
Initial Java vulnerability database download is approximately 1 GB. Scanner output and
inventories stay in scratch; do not commit generated reports or Docker archives. A failing
image still produces its sanitized findings and SBOM, but receives no publishable archive binding.

## Initial 9.5 evidence — 23 December 2026

- 28 infrastructure/security-policy tests pass, including exception expiry, secret handling,
  SARIF severity, missing evidence, archive/SBOM tampering and commit mismatch.
- Actionlint 1.7.12: workflow syntax/expression validation passes. Hosted CodeQL analysis,
  GitHub alert permissions, scheduled/Dependabot runs, matrix image gates and GHCR delivery
  have **not** been executed locally or claimed successful.
- Source vulnerability/secret scan (including npm dev dependencies and Python CI/dev files):
  zero findings; Dockerfile/configuration scan: zero findings. Existing local Python environment
  scan: seven findings below HIGH, zero blockers. It is not a fresh hosted CI environment.
- Four initial HIGH/CRITICAL Java findings remediated with Tomcat 11.0.29,
  Snappy 1.1.10.9 and LZ4 1.11.4; no Spring Boot major upgrade. Maven package succeeds.
  31 targeted Java tests pass (JWT/API controls, Kafka configuration, real disposable Kafka
  exchange and compression compatibility), zero failures/errors/skips.
- AMD64 images rebuild successfully after same-release OS updates. Backend: 23 initial
  HIGH/CRITICAL findings to zero; frontend: nine to zero (one lower-severity finding remains).
  Fraud: 148 to **89 unresolved HIGH/CRITICAL Debian findings** (87 HIGH, two CRITICAL),
  all without a fixed version in the scanner database at verification. These remain release
  blockers; no unreviewed exceptions were added. The ML runtime/model stack is unchanged.
- Disposable patched-container HTTP/session/proxy/financial smoke passes: two balanced
  journals, four entries, two outbox events and zero discrepancies. Fraud readiness and
  fail-closed missing-model checks pass. An initial forced-platform run was blocked by the
  pre-existing native PostgreSQL image; rerun used that native image and emulated AMD64
  application images without replacing existing image tags or development resources.
- The two remaining CRITICAL package advisories are CVE-2025-7458 (`libsqlite3-0`
  3.40.1-2+deb12u2) and CVE-2023-45853 (`zlib1g` 1:1.2.13.dfsg-1+deb12u1).
  HIGH findings are concentrated in four Kerberos libraries (68 package/advisory matches),
  with other Debian runtime packages accounting for the remainder. Counts are scanner
  package/advisory matches, not unique CVEs or demonstrated exploitable application paths.
  Maintainer follow-up: verify Debian advisory applicability (including packaged build
  options), refresh supported bases/security repositories and re-scan; any non-applicability
  exception needs exact evidence, owner and expiry. No applicability assumptions clear these gates.
- CycloneDX SBOMs generated for all three AMD64 images. Local ARM64 security scans and hosted
  CodeQL findings remain unverified. No full regression, deployment, registry push or model
  training was performed; final Phase 9 regression remains milestone 9.7.

References: [CodeQL configuration](https://docs.github.com/en/code-security/code-scanning/creating-an-advanced-setup-for-code-scanning/customizing-your-advanced-setup-for-code-scanning),
[Trivy custom manifest coverage](https://trivy.dev/docs/latest/guide/configuration/skipping/),
[Trivy Python coverage](https://trivy.dev/docs/latest/guide/coverage/language/python/),
[Dependabot options](https://docs.github.com/en/code-security/dependabot/working-with-dependabot/dependabot-options-reference).

## Historical 9.5 fraud-image remediation follow-up

The [follow-up investigation](fraud-container-security.md) maps all original findings to
base/apt layers and evaluates a maintained Python 3.12.16 Trixie image. Runtime pip and the
inherited Kerberos OS libraries are absent. Both AMD64 and ARM64 now report **0 CRITICAL and
53 HIGH** findings, versus 2 CRITICAL/87 HIGH originally. The HIGH findings have no distro
fix reported at scan time and still block publication; no exceptions were added. The linked
report lists affected packages, versions, CVEs, fix availability and recommended resolution.
168 focused tests, real-model prediction compatibility and isolated real Kafka/PostgreSQL
restart/crash recovery pass. Full regression and hosted qualification remain deferred.

## 9.6 gate delta

See [per-advisory review](security-exceptions.md): 106 exact selectors cover 53 unfixed HIGH
fraud OS matches on each architecture until 22 January 2027. They are conditional risk
acceptances, not remediation. The evaluator refuses CRITICAL and any newly advertised fixed
version even if a selector matches. Other images/SAST/config/secrets cannot use these entries.
Publication also requires monitoring-image scans; those have no exceptions. Historical empty
policy statements above belong to initial 9.5 evidence. [Monitoring documentation](monitoring-and-observability.md)
records current verification and remaining release blockers.
