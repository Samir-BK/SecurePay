# Fraud container security remediation — milestone 9.5 follow-up

This is the historical 9.5 remediation checkpoint. Milestone 9.6 adds
[exact expiring exceptions](security-exceptions.md) for the reviewed unfixed HIGH findings;
current monitoring-image blockers and evidence are in [monitoring operations](monitoring-and-observability.md).
The finding inventory below is retained; exceptions do not fix packages.

## Result and release status

On 23 December 2026 the fraud image moved from Python 3.12.12 / Debian 12 Bookworm to
**Python 3.12.16 / Debian 13 Trixie**. Both stages use the official multi-architecture
manifest `sha256:d348349087e79cfc52b4a3eda389c62ff9cee8f71f01cafb9e0f4e3e7eb70c14`.
Same-distribution security updates still run in the refreshed runtime stage. System and
venv pip are removed after the wheel-only build/pip check; no runtime installation is needed.
Exact runtime requirements, inference/event contracts, health behavior, non-root execution,
read-only model mounts, Kafka and risk database integration remain unchanged.

| Trivy v0.77.0 image gate | Before (patched Bookworm) | After AMD64 | After ARM64 |
| ------------------------ | ------------------------: | ----------: | ----------: |
| CRITICAL                 |                         2 |           0 |           0 |
| HIGH                     |                        87 |          53 |          53 |
| MEDIUM                   |                       180 |          71 |          71 |
| LOW                      |                       120 |          68 |          68 |
| UNKNOWN                  |                        21 |          22 |          22 |

**The blocker is reduced, not fully resolved: publication remains blocked by 53 HIGH
findings on each architecture.** No finding was suppressed and the exception policy remains
empty. Scans used the existing exact-archive gate, including vulnerability, secret and image
configuration checks; SBOMs were regenerated. All 53 blockers are OS package/advisory matches,
not Python dependency findings or demonstrated exploitable inference paths. There are 16
unique remaining CVEs versus 33 originally: 22 original CVEs disappear, while five other
advisories apply to the newer distribution. Counts are not interchangeable with unique CVEs.
The local vulnerability DB was updated at 2026-12-23T07:13:21Z. Results are a point-in-time
inventory, not production qualification; hosted CI must re-evaluate its current database.

## Origin of the original 89 findings

All original blockers belonged to Debian 12.15 OS packages. None originated in the copied
application or Python wheel layers. The patched Bookworm image still had distribution
packages for which Trivy reported no fixed version. Their final installed layer attribution
was:

| Layer (uncompressed DiffID)                                               | Source                                                                                                                          | HIGH/CRITICAL matches |
| ------------------------------------------------------------------------- | ------------------------------------------------------------------------------------------------------------------------------- | --------------------: |
| `sha256:9eb9a78eeb101ab215acf43ffb2a709d5fca9ca2a22178564c7ee5cc30774c60` | Official Debian Bookworm root filesystem: gzip, libacl1, libtinfo6, ncurses-base, ncurses-bin                                   |                     5 |
| `sha256:78a4eeeff9630145665d0439c75b49eb0fb4ae92de07a5fa541365d8587ac5aa` | Official Python build/runtime dependencies: libsqlite3-0 and libncursesw6                                                       |                     9 |
| `sha256:7a8c91ad74613b292c43e97a24914e02b0bbdc0f664cee5a2ce036a29bd45c1c` | Application's apt security-update layer: four Kerberos libraries, dpkg, libc-bin/libc6, libsystemd0/libudev1, perl-base, zlib1g |                    75 |

The update-layer attribution means that apt last changed those inherited packages; it does
not mean application code introduced Kerberos. Its four libraries (`libgssapi-krb5-2`,
`libk5crypto3`, `libkrb5-3`, `libkrb5support0`, version 1.20.1-2+deb12u5) contributed 68
matches alone. The newer official base no longer includes those OS packages; they were not
needed for this service's supported Kafka authentication and binary PostgreSQL driver.
The two original CRITICAL advisories were CVE-2025-7458 in libsqlite3-0 3.40.1-2+deb12u2
and CVE-2023-45853 in zlib1g 1:1.2.13.dfsg-1+deb12u1. Neither remains reported for the
newly selected distribution/package versions; SQLite still has separate HIGH findings below.

## Base selection and safe removal

Trixie is Debian's maintained stable release and the official Python tag retains CPython
3.12 and glibc/manylinux wheel compatibility. The selected manifest includes both AMD64
and ARM64. Rebuilding the whole image avoids copying Python binaries/venvs across different
distributions. NumPy, pandas, SciPy, scikit-learn, joblib, Kafka and psycopg versions were
compared against the old image and stayed identical. No model was retrained or replaced.

Staying on the already upgraded Bookworm image did not fix the initial 89 blockers.
Alpine would change libc/wheel compatibility; building a new scientific wheel stack would
be a disproportionate change. An ad hoc distroless assembly or forced deletion of essential
Debian packages would add maintenance risk. Trixie plus removal of runtime pip is the simplest
verified improvement. Removing apt with autoremove was evaluated but rejected: the simulation
would remove protected packages and libstdc++6, which native ML code needs. Removing remaining
systemd/util-linux/curses packages also conflicts with required distribution dependencies.
No force-removal options or package database deletion are used. SQLite, TLS roots, native C++
libraries and ordinary Python standard-library behavior are retained and tested.

## Remaining HIGH findings and recommended resolution

Every entry below is HIGH and has **no fixed Debian 13 version reported by Trivy** at the
recorded scan. All remain blocking. Installed versions and match counts are identical on
AMD64/ARM64 (architecture suffixes omitted). Do not assume that absence of a distro fix means
an upstream fix cannot exist; verify the current Debian tracker before choosing remediation.

| Affected package | Installed version                   | HIGH matches | Fixed distro version |
| ---------------- | ----------------------------------- | -----------: | -------------------- |
| `bsdutils`       | `1:2.41.5-0+deb13u1`                |            4 | Not reported         |
| `dpkg`           | `1.22.22`                           |            1 | Not reported         |
| `libacl1`        | `2.3.2-2+b1`                        |            1 | Not reported         |
| `libblkid1`      | `2.41.5-0+deb13u1`                  |            4 | Not reported         |
| `libc-bin`       | `2.41-12+deb13u6`                   |            1 | Not reported         |
| `libc6`          | `2.41-12+deb13u6`                   |            1 | Not reported         |
| `liblastlog2-2`  | `2.41.5-0+deb13u1`                  |            4 | Not reported         |
| `libmount1`      | `2.41.5-0+deb13u1`                  |            4 | Not reported         |
| `libncursesw6`   | `6.5+20250216-2`                    |            1 | Not reported         |
| `libsmartcols1`  | `2.41.5-0+deb13u1`                  |            4 | Not reported         |
| `libsqlite3-0`   | `3.46.1-7+deb13u2`                  |            6 | Not reported         |
| `libsystemd0`    | `257.13-1~deb13u1`                  |            1 | Not reported         |
| `libtinfo6`      | `6.5+20250216-2`                    |            1 | Not reported         |
| `libudev1`       | `257.13-1~deb13u1`                  |            1 | Not reported         |
| `libuuid1`       | `2.41.5-0+deb13u1`                  |            4 | Not reported         |
| `login`          | `1:4.16.0-2+really2.41.5-0+deb13u1` |            4 | Not reported         |
| `mount`          | `2.41.5-0+deb13u1`                  |            4 | Not reported         |
| `ncurses-base`   | `6.5+20250216-2`                    |            1 | Not reported         |
| `ncurses-bin`    | `6.5+20250216-2`                    |            1 | Not reported         |
| `perl-base`      | `5.40.1-6+deb13u1`                  |            1 | Not reported         |
| `util-linux`     | `2.41.5-0+deb13u1`                  |            4 | Not reported         |

| Advisory group                                                                                                      | CVEs                                                                                                 | Recommended resolution                                                                                                             |
| ------------------------------------------------------------------------------------------------------------------- | ---------------------------------------------------------------------------------------------------- | ---------------------------------------------------------------------------------------------------------------------------------- |
| util-linux family: bsdutils, libblkid1, liblastlog2-2, libmount1, libsmartcols1, libuuid1, login, mount, util-linux | CVE-2026-76642, CVE-2026-78408, CVE-2026-78409, CVE-2026-78410                                       | Track Debian util-linux fixes and refresh the pinned base; do not strip required/protected dependencies to clear scanner metadata. |
| glibc: libc6, libc-bin                                                                                              | CVE-2026-146838                                                                                      | Consume a supported distro security update/new base once available, then recheck native model/Kafka compatibility.                 |
| SQLite: libsqlite3-0                                                                                                | CVE-2026-119373, CVE-2026-119374, CVE-2026-119379, CVE-2026-119586, CVE-2026-154739, CVE-2026-154740 | Track patched Debian SQLite; retain Python sqlite3 support instead of silently breaking the standard library.                      |
| ncurses: libncursesw6, libtinfo6, ncurses-base, ncurses-bin                                                         | CVE-2025-69720                                                                                       | Refresh when supported ncurses packages are patched; preserve readline/stdlib dependencies.                                        |
| systemd libraries: libsystemd0, libudev1                                                                            | CVE-2026-16742                                                                                       | Track Debian library updates; these are library packages, not a running systemd daemon.                                            |
| dpkg                                                                                                                | CVE-2026-91094                                                                                       | Consume a patched dpkg package; retain package inventory and gate visibility.                                                      |
| ACL library: libacl1                                                                                                | CVE-2026-54369                                                                                       | Track a supported libacl fix and rebuild.                                                                                          |
| perl-base                                                                                                           | CVE-2026-9538                                                                                        | Track the distro Perl fix; do not force-remove required distribution packages.                                                     |

If a fix remains unavailable, independently verify package/build applicability and document
specific compensating controls and ownership before proposing any exact, expiring exception
under the [existing policy](security-scanning.md#finding-policy-and-exceptions). This change
adds no exceptions and gives no release approval. A further supported base change is an option
if it demonstrably clears blockers and passes the same compatibility and Kafka tests; changing
Python minor/ML versions or removing native dependencies blindly is not a safe shortcut.

## Focused validation

- **168 selected fraud-service tests pass**: loader integrity/metadata, exact input validation,
  threshold behavior, fail-closed inference/readiness, application lifecycle, Kafka producer/
  processor/worker/lifecycle and secret-file entrypoint. This was not the full Python suite.
- Both architecture images build with wheel-only dependencies and pip check. The unchanged
  Trivy gate scans their exported archives, generates CycloneDX SBOMs, and intentionally exits
  nonzero for the remaining 53 HIGH findings on each architecture. No CRITICAL, secret or
  failed image-configuration findings remain. Generated reports stay in private scratch.
- Six fixed input cases, including LOW_RISK and REVIEW_REQUIRED, were run with the independently
  pinned verified model in the old AMD64 image and both new images with no network, read-only
  filesystems/model mounts, dropped capabilities and non-root users. All 12 candidate
  predictions match the baseline decisions, threshold, model version/digest and probabilities
  within 1e-12. Runtime dependency versions match exactly. Model/metadata hashes are unchanged.
- `python3 ai-service/docker/verify-container.py` passes with the real model and disposable
  Kafka/PostgreSQL: delivery/explicit offsets, two durable assessments, duplicate/restart
  reuse, crash-before-publication recovery, non-root/read-only operation, invalid-digest
  readiness rejection and graceful SIGTERM. Final input offset is three; replay does not
  duplicate the first assessment. New assertions confirm absence of runtime pip, working TLS
  roots, libstdc++/sqlite3 and Kafka/PostgreSQL imports.
- No backend/frontend/full regression, model training, deployment, registry push or admission
  cutover was performed. Async remains disabled by default; the isolated fraud-only harness
  does not start the financial backend or alter the database fraud gate.

## Reproduction

From the repository root, choose unused local image tags and private scratch paths:

```sh
docker buildx build --platform linux/amd64 --no-cache-filter runtime --load -t securepay-fraud-check:amd64 ai-service
docker save --output /private/scratch/fraud-amd64.tar securepay-fraud-check:amd64
python infrastructure/security/scan.py image --trivy /private/scratch/trivy --cache /private/scratch/cache --archive /private/scratch/fraud-amd64.tar --component fraud --arch amd64 --output /private/scratch/evidence
# The image gate currently exits nonzero; its summary and SBOM remain available.
# Repeat for linux/arm64 with an independent cache for concurrent scans.
cd ai-service
python -m pytest -q tests/test_model_loader.py tests/test_inputs_and_prediction.py tests/test_application.py tests/test_kafka_processor.py tests/test_kafka_worker.py tests/test_kafka_lifecycle.py tests/test_container_entrypoint.py tests/test_kafka_config_and_producer.py
cd ..
python3 ai-service/docker/verify-container.py
```

Install the pinned scanner using the [existing instructions](security-scanning.md#reproduction).
The real-model harness requires the existing independently approved local artifacts and owns
its project, secrets, topics and volumes. It removes only its disposable resources; it does not
use development databases, commit model artifacts or start MLflow.

References: [official Python image](https://hub.docker.com/_/python),
[Debian supported releases](https://www.debian.org/releases/),
[Debian security tracker](https://security-tracker.debian.org/tracker/).
