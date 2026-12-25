# Reviewed fraud-image exceptions — milestone 9.6

These are temporary, context-dependent risk acceptances, not fixes or assertions that Debian
packages are globally safe. Official Debian tracker descriptions/statuses were reviewed on
23 December 2026 for all 16 CVEs. The only entries are exact HIGH package/version/CVE matches
in the Debian fraud image on AMD64 and ARM64: 53 per architecture, 106 selectors. They expire
**22 January 2027**, owner **securepay-maintainer**. No wildcard, CRITICAL, fixable HIGH,
application/SAST, other image or new advisory is covered. A newly advertised fixed version
blocks immediately even before expiry. All findings remain visible in sanitized reports.

Applicability is limited to the supplied non-root (10001), dropped-capability,
no-new-privileges, read-only fraud service, trusted read-only artifact mounts, no Docker socket,
no host namespaces/volumes and PostgreSQL-only runtime. Public prediction, arbitrary artifact
upload, SQLite input, interactive terminals and privileged administration are absent. Deployment
changes invalidate these assumptions and require review; image publication is not deployment
approval. Runtime assertions are in the isolated container verifier and monitoring tests.

Do not extend expiry automatically. Before renewal: check current Debian security status and
base updates, rerun both architecture scans and footprint assertions, document applicability
and retest the real model/Kafka flow. Prefer a supported patched package/base; do not force-remove
native/essential dependencies or bypass the gate. If any assumption cannot be verified, remove
the affected selector and keep publication blocked. The JSON file is the executable inventory;
[the package inventory](fraud-container-security.md#remaining-high-findings-and-recommended-resolution)
records all affected versions and counts. New versions require fresh selectors/review.

## CVE-2025-69720

[Debian advisory](https://security-tracker.debian.org/tracker/CVE-2025-69720).

The vulnerable infocmp CLI is not invoked by inference or Kafka processing; no untrusted terminal database or interactive terminal input is accepted.

Residual risk: a compromised runtime/operator or a future capability/input change can invalidate
this assessment. No privileged/interactive or untrusted native-input use is approved. Resolution:
consume the supported Debian fix/new base when available and remove the exception.

## CVE-2026-119373

[Debian advisory](https://security-tracker.debian.org/tracker/CVE-2026-119373).

Runtime persistence uses PostgreSQL only. No SQLite database, SQL/FTS/session changeset or sqlite shell input is accepted; trusted model files are independently hash-pinned and read-only.

Residual risk: a compromised runtime/operator or a future capability/input change can invalidate
this assessment. No privileged/interactive or untrusted native-input use is approved. Resolution:
consume the supported Debian fix/new base when available and remove the exception.

## CVE-2026-119374

[Debian advisory](https://security-tracker.debian.org/tracker/CVE-2026-119374).

Runtime persistence uses PostgreSQL only. No SQLite database, SQL/FTS/session changeset or sqlite shell input is accepted; trusted model files are independently hash-pinned and read-only.

Residual risk: a compromised runtime/operator or a future capability/input change can invalidate
this assessment. No privileged/interactive or untrusted native-input use is approved. Resolution:
consume the supported Debian fix/new base when available and remove the exception.

## CVE-2026-119379

[Debian advisory](https://security-tracker.debian.org/tracker/CVE-2026-119379).

Runtime persistence uses PostgreSQL only. No SQLite database, SQL/FTS/session changeset or sqlite shell input is accepted; trusted model files are independently hash-pinned and read-only.

Residual risk: a compromised runtime/operator or a future capability/input change can invalidate
this assessment. No privileged/interactive or untrusted native-input use is approved. Resolution:
consume the supported Debian fix/new base when available and remove the exception.

## CVE-2026-119586

[Debian advisory](https://security-tracker.debian.org/tracker/CVE-2026-119586).

Runtime persistence uses PostgreSQL only. No SQLite database, SQL/FTS/session changeset or sqlite shell input is accepted; trusted model files are independently hash-pinned and read-only.

Residual risk: a compromised runtime/operator or a future capability/input change can invalidate
this assessment. No privileged/interactive or untrusted native-input use is approved. Resolution:
consume the supported Debian fix/new base when available and remove the exception.

## CVE-2026-146838

[Debian advisory](https://security-tracker.debian.org/tracker/CVE-2026-146838).

The affected CP1255 yi_US locale is absent; LANG and LC_ALL are pinned to C.UTF-8, no locale generation or attacker-selected C character conversion is supported.

Residual risk: a compromised runtime/operator or a future capability/input change can invalidate
this assessment. No privileged/interactive or untrusted native-input use is approved. Resolution:
consume the supported Debian fix/new base when available and remove the exception.

## CVE-2026-154739

[Debian advisory](https://security-tracker.debian.org/tracker/CVE-2026-154739).

Runtime persistence uses PostgreSQL only. No SQLite database, SQL/FTS/session changeset or sqlite shell input is accepted; trusted model files are independently hash-pinned and read-only.

Residual risk: a compromised runtime/operator or a future capability/input change can invalidate
this assessment. No privileged/interactive or untrusted native-input use is approved. Resolution:
consume the supported Debian fix/new base when available and remove the exception.

## CVE-2026-154740

[Debian advisory](https://security-tracker.debian.org/tracker/CVE-2026-154740).

Runtime persistence uses PostgreSQL only. No SQLite database, SQL/FTS/session changeset or sqlite shell input is accepted; trusted model files are independently hash-pinned and read-only.

Residual risk: a compromised runtime/operator or a future capability/input change can invalidate
this assessment. No privileged/interactive or untrusted native-input use is approved. Resolution:
consume the supported Debian fix/new base when available and remove the exception.

## CVE-2026-16742

[Debian advisory](https://security-tracker.debian.org/tracker/CVE-2026-16742).

Only libsystemd/libudev libraries are present, not systemd-homed or its privileged user-management daemon; there is no homed-managed login path.

Residual risk: a compromised runtime/operator or a future capability/input change can invalidate
this assessment. No privileged/interactive or untrusted native-input use is approved. Resolution:
consume the supported Debian fix/new base when available and remove the exception.

## CVE-2026-54369

[Debian advisory](https://security-tracker.debian.org/tracker/CVE-2026-54369).

No privileged ACL pathname operation accepts untrusted paths; service is UID 10001 without capabilities and mounts only explicitly trusted read-only artifacts.

Residual risk: a compromised runtime/operator or a future capability/input change can invalidate
this assessment. No privileged/interactive or untrusted native-input use is approved. Resolution:
consume the supported Debian fix/new base when available and remove the exception.

## CVE-2026-76642

[Debian advisory](https://security-tracker.debian.org/tracker/CVE-2026-76642).

Local privileged mount helper post-hooks are not used; image UID 10001, dropped capabilities, no-new-privileges and no writable fstab/host mounts prevent the reviewed prerequisite.

Residual risk: a compromised runtime/operator or a future capability/input change can invalidate
this assessment. No privileged/interactive or untrusted native-input use is approved. Resolution:
consume the supported Debian fix/new base when available and remove the exception.

## CVE-2026-78408

[Debian advisory](https://security-tracker.debian.org/tracker/CVE-2026-78408).

The service never invokes privileged nsenter or joins host cgroups; non-root no-new-privileges containers have no host namespaces or migration descriptors.

Residual risk: a compromised runtime/operator or a future capability/input change can invalidate
this assessment. No privileged/interactive or untrusted native-input use is approved. Resolution:
consume the supported Debian fix/new base when available and remove the exception.

## CVE-2026-78409

[Debian advisory](https://security-tracker.debian.org/tracker/CVE-2026-78409).

No fstab-authorized X-mount.subdir workflow, privileged mount operation or host filesystem is exposed to model/Kafka input; capabilities are dropped.

Residual risk: a compromised runtime/operator or a future capability/input change can invalidate
this assessment. No privileged/interactive or untrusted native-input use is approved. Resolution:
consume the supported Debian fix/new base when available and remove the exception.

## CVE-2026-78410

[Debian advisory](https://security-tracker.debian.org/tracker/CVE-2026-78410).

No privileged bind mount or X-mount owner/group/mode operation consumes customer input; read-only rootfs and no-new-privileges constrain local utility prerequisites.

Residual risk: a compromised runtime/operator or a future capability/input change can invalidate
this assessment. No privileged/interactive or untrusted native-input use is approved. Resolution:
consume the supported Debian fix/new base when available and remove the exception.

## CVE-2026-91094

[Debian advisory](https://security-tracker.debian.org/tracker/CVE-2026-91094).

The runtime never unpacks dpkg source/quilt packages; dependency installation is build-only from pinned binary wheels, and runtime pip is absent.

Residual risk: a compromised runtime/operator or a future capability/input change can invalidate
this assessment. No privileged/interactive or untrusted native-input use is approved. Resolution:
consume the supported Debian fix/new base when available and remove the exception.

## CVE-2026-9538

[Debian advisory](https://security-tracker.debian.org/tracker/CVE-2026-9538).

The runtime does not load Perl Archive::Tar or process Perl tar archives; the vulnerable module is absent and model artifacts are independently hash-pinned.

Residual risk: a compromised runtime/operator or a future capability/input change can invalidate
this assessment. No privileged/interactive or untrusted native-input use is approved. Resolution:
consume the supported Debian fix/new base when available and remove the exception.
