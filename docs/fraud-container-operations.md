# Fraud service containers — Phase 7

The optional `fraud` Compose profile runs internal inference/transport and a dedicated
risk PostgreSQL instance. It does **not** enable Java asynchronous admission, select a
backend fraud policy, seed approvals, start MLflow or create financial payments. Keep
`TRANSFER_ASYNC_ENABLED=false` and the existing database cutover unchanged.

## Image and topology

`ai-service/Dockerfile` uses Python 3.12.16 slim Trixie pinned by manifest digest,
a wheel-only dependency stage and the existing exact runtime requirements. Runtime pip is
removed after installation; update dependencies by rebuilding, not installing in a live container.
See [9.5 image findings and compatibility evidence](fraud-container-security.md). The final
image contains only the virtual environment and application packages: no tests,
notebooks, datasets, model binaries, MLflow, credentials or build toolchain. UID/GID
10001 executes Uvicorn, one process/consumer per container. The allowlist
`.dockerignore` excludes everything except those packages and requirements.

The runtime has a read-only root filesystem, bounded writable `/tmp`, dropped Linux
capabilities, no-new-privileges and an init process forwarding termination. Its only
HTTP routes are internal `/health` and `/ready`; port 8000 is not published. Readiness
requires trusted model startup, schema verification and a healthy Kafka worker, not
just a running HTTP server. A worker failure leaves the process unready for controlled
operator action; Docker health checks do not restart an unhealthy process automatically.

`risk-postgres` has **no host port** and only joins the internal `risk` network. Its new
`risk_postgres_data` volume is separate from the unchanged financial `postgres_data`.
The fraud runtime also joins the existing default network to reach `kafka:19092`.
Existing financial PostgreSQL, Kafka services, volumes and host ports are preserved.
This is local infrastructure isolation, not a fully segmented production deployment.

`fraud-migrate` is a non-root one-shot job using the same image, with both runtime and
migration secrets. It waits for the dedicated database health check and runs the
existing checksum-verified `python -m app.storage.migrate`. Runtime startup depends on
successful migration and healthy Kafka; it receives **only** the application secret,
never admin/migration secrets. The migrator cannot be a PostgreSQL superuser and the
runtime cannot own the schema. Backend Flyway migrations are untouched.

## First setup

Use Docker Compose v2 with dependency conditions and long bind-mount syntax support.
From the repository root, copy only missing settings from root `.env.example` into your
private `.env`; do not overwrite existing development configuration. The profile is
off during ordinary `docker compose up`. Existing services need no fraud secrets.

Create **three distinct random passwords** in files outside the repository, using your
secret manager or a private directory. Set these **absolute file paths**, not values:

- `FRAUD_DB_ADMIN_PASSWORD_FILE`
- `FRAUD_DB_APP_PASSWORD_FILE`
- `FRAUD_DB_MIGRATOR_PASSWORD_FILE`

Compose mounts each file only into services granted access. The non-root service must
be able to read its mounted secret: with file-backed Compose secrets, host ownership
and permissions apply; Compose does not remap file UID/GID. On Linux, grant UID 10001
read permission through appropriate ownership or ACLs. Avoid globally readable secret
locations. Files remain sensitive; Compose secrets are not an encrypted vault. See
[Docker secret handling](https://docs.docker.com/compose/how-tos/use-secrets/).

The PostgreSQL image uses its admin `_FILE` setting. First-volume bootstrap creates
fixed `securepay_risk_app` and `securepay_risk_migrator` roles with independent passwords,
no privileged role flags or memberships, assigns the dedicated `securepay_risk` database
to the migrator, and revokes public database access. Passwords are safely quoted by psql,
not embedded in SQL scripts, image layers or command arguments. Initialization runs
**only on an empty volume**. Replacing secret files later does not rotate existing DB
passwords; coordinate an explicit role-password rotation and container recreation.
Never delete a volume to rotate credentials. Migration and runtime credentials stay
separate even though the migration command needs the runtime identity configuration.

Explicitly select the trusted model and metadata:

```dotenv
FRAUD_MODEL_FILE=./ml/artifacts/fraud_model.joblib
FRAUD_METADATA_FILE=./ml/artifacts/model_metadata.json
FRAUD_EXPECTED_SHA256=<independently-reviewed-release-digest>
FRAUD_EXPECTED_METADATA_SHA256=<independently-reviewed-metadata-digest>
FRAUD_MODEL_VERSION=1.0.0
```

Both files are mounted read-only individually, with automatic host directory creation
disabled. The model directory is not writable or scanned for a "latest" artifact.
The existing loader verifies model SHA-256, metadata pin, model version, feature order,
positive class, library compatibility and the approved 0.25 threshold before readiness.
Missing/invalid pins fail closed. Do not derive trust merely by hashing an untrusted
pickle; obtain the expected digest independently. Never replace verified artifacts to
make a container start.

```sh
docker compose --profile fraud config --quiet
docker compose --profile fraud build fraud-service
docker compose --profile fraud up -d --wait kafka risk-postgres
```

**Provision the existing six topics using the backend's existing opt-in Spring
Kafka admin**, as described in [Kafka setup](kafka-local-setup.md), with
`SECUREPAY_KAFKA_ENABLED=true` and admission still false. The fraud service does not
create topics. If Spring previously provisioned the broker, inspect the existing topic
configuration instead of creating parallel topics or changing partition counts. Broker
health alone does not mean topics exist. Then:

```sh
docker compose --profile fraud up -d --wait fraud-service
docker compose --profile fraud ps -a
docker compose --profile fraud exec fraud-service python -c "import urllib.request; print(urllib.request.urlopen('http://127.0.0.1:8000/ready',timeout=3).read().decode())"
```

The profile opts **Python transport** in explicitly (`FRAUD_KAFKA_ENABLED=true` in the
container); host Python still defaults off. This is not a backend execution cutover.
Do not start a development host assessor in the same group while testing this profile.
No assessment is created until an eligible v2 request arrives. Unsupported requests
retain the existing safe DLQ/halt behavior; never generate synthetic production approvals.

## Upgrades, shutdown and recovery

```sh
# Apply pending risk-only migrations explicitly for an image upgrade:
docker compose --profile fraud stop fraud-service
docker compose --profile fraud build fraud-migrate fraud-service
docker compose --profile fraud run --rm fraud-migrate
docker compose --profile fraud up -d --force-recreate --wait fraud-service
# Stop only the optional runtime/database; preserve every volume:
docker compose --profile fraud stop fraud-service risk-postgres
```

Do not use `docker compose down -v` on development infrastructure. The default profile
may include your financial database, and volume removal destroys durable decisions.
Compose startup ordering is not a distributed upgrade coordinator: stop the runtime
before schema upgrades and back up the risk database. A failed migration prevents the
runtime dependency from starting. No runtime auto-migration or DDL rights are added.

SIGTERM reaches Uvicorn through init; Uvicorn permits 40 seconds graceful shutdown and
Compose permits 60 seconds, exceeding the worker's 30-second budget. Finite native
Kafka/DB calls remain bounded but are not forcibly cancelled by Python. Kill/recreate
recovers from persisted assessment bytes and delivery leases, not by scoring again.
See [durable recovery](risk-failure-recovery.md) for audited intervention, retry budgets,
leases and dead letters. An unhealthy service must be diagnosed, not blindly restarted
with reset offsets or a new group. A wrong pin is corrected by selecting the approved
release, not disabling verification.

## Reproducible isolated verification

```sh
python3 ai-service/docker/verify-container.py
cd ai-service
python -m pytest -q -m 'integration or not integration'
```

The container harness builds the real image in a random Compose project, starts only
its own broker and risk database, removes Kafka host-port publication, creates matching
six-topic **test fixtures**, and uses the existing reviewed model read-only. It verifies
startup/non-root credentials isolation, real Kafka inference/correlation, stored results,
confirmed input offsets, container recreation with persistent volume, idempotent
migration, duplicate replay, an actual process crash after a second assessment commits
but before publication, graceful SIGTERM, and invalid-digest readiness
failure. It removes only its project containers/networks/volumes in `finally`; it never
starts the financial database or accesses development data. Docker and the reviewed
artifact must be available; failure is not silently skipped. Broad crash-window,
publication-failure and recovery tests remain in the Kafka/PostgreSQL regression suite.

## Verification recorded on 2026-12-21

The image built and the isolated Compose harness passed on **Linux ARM64** with
PostgreSQL 17 and Kafka 4.4.0, using the existing reviewed model without retraining.
The real inference fixture returned `LOW_RISK` with wire probability `0.235750`.
Two unique assessments remained after original/replayed/crash-recovered processing;
input offset **3** was confirmed only after result delivery, with persisted original
result hashes and one evaluation attempt per assessment. An incorrect SHA-256 pin
returned HTTP 503 readiness. Graceful shutdown, non-root UID, read-only model mounts,
management-secret isolation and idempotent migrations passed. Test project containers,
networks and volumes were removed without touching development resources.

The full fraud suite passed **328 tests: 298 unit and 30 real Kafka/PostgreSQL integration**,
with zero failures, errors, skips or warnings. The six new secret-entrypoint tests also
passed a targeted rerun after environment isolation was tightened. These are fresh
Python/container results; no fresh backend/frontend/browser or offline-training run is
claimed. AMD64, vulnerability scanning, real deployment TLS and load tests were not run.

## Limitations

This is a hardened local Compose foundation, not a production deployment qualification.
The single Kafka broker and single PostgreSQL node are not HA. Internal Compose uses
plaintext Kafka and PostgreSQL without TLS; remote environments require verified TLS,
Kafka authentication/ACLs, managed secrets, backup/restore drills, resource sizing,
image vulnerability scans/signing and deployment policy. Base digest updates require
review/rebuild; dependency pins are not a vulnerability assessment. Runtime transitive
Python dependencies are resolver-selected, not a complete hash-locked supply chain.
No public prediction endpoint, monitoring stack or MLflow runtime dependency is added.
At-least-once publication can duplicate broker messages; database durability and
consumer deduplication remain essential. No backend admission or live cutover is approved.

## Full-payment controlled activation test

The [Phase 7 integration review](phase-7-integration-review.md) documents the separate
`verify-payment-lifecycle.py --browser` harness. It adds a disposable financial database,
actual Spring HTTP/topic provisioning and real frontend testing to the container
foundation. Activation is scoped to that test database; it never reverses the one-way
gate or authorizes shared/live cutover. Follow the documented pause-only rollback safeguards.
