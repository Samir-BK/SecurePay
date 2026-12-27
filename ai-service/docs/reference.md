# SecurePay fraud inference foundation

> Detailed reference, including milestone history. Statements dated to a milestone describe
> that time. For an overview and quick start, see the [README](../README.md).

Internal Python inference foundation for the verified isotonic-calibrated Random Forest. This service does not move money or approve ledger posting. It exposes **only** `GET /health` and `GET /ready`; there is no public prediction, training, model-upload, registry or documentation endpoint. Milestone 7.9.2 adds opt-in Kafka consumption and assessment production, disabled by default. Asynchronous payment admission remains disabled and is controlled separately by the backend.

## Setup

Use Python 3.12. From the repository root:

```sh
cd ai-service
python3.12 -m venv .venv
. .venv/bin/activate
python -m pip install -r requirements-dev.txt
python -m pytest -q
```

Production installation needs only `requirements.txt`. Dependencies are pinned to the serialization/runtime versions used by the existing verified model, including scikit-learn 1.10.0, NumPy 2.5.5, pandas 3.1.2 and joblib 1.6.0. FastAPI, Pydantic, Uvicorn, confluent-kafka 2.16.1 and psycopg[binary] 3.3.4 are pinned too; real Kafka 4.4.0 interoperability is tested. MLflow is deliberately absent: neither startup nor prediction contacts a registry, discovers a candidate alias, trains or downloads a model. Review compatibility and rerun tests before changing these pins.

Model artifacts are preserved in `../ml/artifacts/`; this directory does not copy, modify or regenerate them. Model binaries may be absent from a fresh clone. Provision the independently reviewed artifact and its metadata before starting the service.

## Explicit artifact trust and configuration

Joblib/pickle artifacts can execute code during deserialization. **Only load artifacts from a trusted source.** A hash verifies bytes against your independently trusted release record; it does not make an arbitrary model safe. Do not obtain the expected digest from an untrusted artifact's adjacent metadata and assume that establishes trust. Protect both configuration and artifact files from unauthorized writes. Model paths are local paths resolved relative to the process working directory, not URLs.

The existing verified notebook artifact has model version `1.0.0` and this SHA-256:

```text
d41ae85a1fd765b2e4381cac3f3610045e62d6fb0de452cb1b4e7864613be747
```

From `ai-service/`, configure that specific artifact:

```sh
export FRAUD_MODEL_PATH=../ml/artifacts/fraud_model.joblib
export FRAUD_METADATA_PATH=../ml/artifacts/model_metadata.json
export FRAUD_EXPECTED_SHA256=d41ae85a1fd765b2e4381cac3f3610045e62d6fb0de452cb1b4e7864613be747
export FRAUD_MODEL_VERSION=1.0.0
export FRAUD_POLICY_THRESHOLD=0.25
python -m uvicorn securepay_fraud.main:app --host 127.0.0.1 --port 8001
```

Use a free port; do not interrupt an existing development service. `.env.example` lists configuration, but the application **does not automatically read `.env` files**. Export configuration explicitly. Do not use Uvicorn `--reload` for model-serving operation. Each worker/process independently loads one model during startup; use one worker initially to avoid redundant memory usage.

| Variable                         | Requirement                                                              |
| -------------------------------- | ------------------------------------------------------------------------ |
| `FRAUD_MODEL_PATH`               | Required local trusted joblib file; maximum 128 MiB                      |
| `FRAUD_METADATA_PATH`            | Required local UTF-8 JSON metadata file; maximum 1 MiB                   |
| `FRAUD_EXPECTED_SHA256`          | Required independently configured lowercase 64-character model SHA-256   |
| `FRAUD_MODEL_VERSION`            | Required exact metadata model version                                    |
| `FRAUD_POLICY_THRESHOLD`         | Optional; defaults to the approved `0.25`; other thresholds are rejected |
| `FRAUD_EXPECTED_METADATA_SHA256` | Optional independent metadata integrity pin                              |

Startup validates metadata before deserialization, then hashes a bounded model byte snapshot and deserializes **that same snapshot**, avoiding a second path read after verification. Required metadata fields are `model_version`, `features`, `positive_class`, `threshold`, `algorithm`, `calibration` and either `sklearn_version` or `versions.scikit-learn`. Both existing notebook and reusable-pipeline metadata formats are supported. Conflicting version/digest declarations, duplicate JSON keys and nonfinite constants are rejected.

The exact feature order must be `amount`, `sender_balance`, `recipient_balance`; positive class must be integer `1`, threshold `0.25`, algorithm `Random Forest`, calibration `isotonic` and scikit-learn version `1.10.0`, matching the installed runtime. The deserialized object must be a fitted isotonic `CalibratedClassifierCV` ensemble containing fitted Random Forest estimators, with matching feature names and binary classes `[0, 1]`. Startup performs a validated probability warmup before marking the service ready.

## Health and failure behavior

```sh
curl --fail http://127.0.0.1:8001/health
curl --fail http://127.0.0.1:8001/ready
```

- `/health`: HTTP 200, `{"status":"UP"}` while the application is running. This is liveness, not permission to process payments.
- `/ready`: HTTP 200, `{"status":"READY"}` after successful model verification/warmup and, when transport is enabled, a healthy assigned Kafka worker. Otherwise HTTP 503, `{"status":"NOT_READY"}`.

Invalid configuration, missing files, digest/metadata/compatibility mismatches or warmup failure leave the application live but unready, with no usable predictor. There is no fallback model or automatic reload. Correct the deployment and restart. Inference failures also latch the predictor unready until restart. Logs contain fixed failure codes, not artifact paths, inputs, exception contents or probability outputs. Health responses do not disclose model metadata.

## Internal prediction contract

`securepay_fraud.predictor.Predictor` is an internal Python API constructed from `model_loader.load_trusted_model(Settings(...))`, or available internally as `app.state.runtime.predictor` after startup. It is not exposed over HTTP.

Inputs are validated by the frozen `TransferFeatures` Pydantic schema:

```python
from securepay_fraud.schemas import TransferFeatures

features = TransferFeatures(
    amount="50.00",
    sender_balance="5000.00",
    recipient_balance="2000.00",
)
```

Use decimal strings or `Decimal` for exact monetary inputs. Values must be finite EUR amounts with no fractional cents, at most `99,999,999,999,999,999.99`; balances may be zero and the transfer amount must be positive. Booleans, nulls, unknown fields and malformed values are rejected. Validation preserves `Decimal`; conversion to floating-point happens only at the model feature boundary because scikit-learn requires numeric features. No financial arithmetic or balance mutation occurs here.

Prediction calls `predict_proba()` in verified feature order and uses the class-1 probability without rounding: scores **greater than or equal to 0.25** return `REVIEW_REQUIRED`, lower scores return `LOW_RISK`. Internal results include score, threshold, model version and artifact digest. Invalid probabilities (shape, nonfinite values, range or probability mass) and estimator errors raise a sanitized `FraudServiceError`; they never produce a default low-risk result. Invalid caller input rejects that call without poisoning a healthy model. Prediction is serialized per process to provide consistent inference/readiness failure behavior.

A low-risk score is not a payment authorization. Ownership, current eligibility, sufficient funds, fresh assessment correlation, fraud gating and ledger invariants remain the backend's responsibility. In particular the trained model supports only `amount <= sender_balance`. Prediction rejects unsupported inputs before calling the estimator; this is a snapshot-domain check, and the backend still rechecks live funds at posting time.

## Structure and tests

```text
ai-service/
  app/kafka/         # Durable consumer/producer, processor, retries and safe diagnostic contracts
  app/storage/       # Dedicated PostgreSQL store, versioned migrations and audited intervention CLI
  app/recovery.py    # Persistence-before-publication and bounded recovery orchestration
  securepay_fraud/
    config.py        # Explicit environment configuration and approved constants
    schemas.py       # Validated monetary features, internal result and health schemas
    events.py        # Versioned request/result contracts; no Kafka transport
    model_loader.py  # Digest/metadata checks and compatible fitted model loading
    predictor.py     # Validated class probability, threshold and fail-closed behavior
    errors.py        # Sanitized stable failure codes
    main.py          # Once-per-startup loading and health/readiness endpoints
    __init__.py
  tests/             # Small synthetic model fixtures; no production artifact required
  requirements.txt
  requirements-dev.txt
  pytest.ini
  .env.example
```

Tests use disposable small fitted models, not retraining or modifying the verified model. They cover input precision, threshold boundaries, artifact integrity before deserialization, metadata compatibility, the hashed-byte snapshot, invalid model/probability outputs, startup/load-once behavior, readiness degradation and the absence of public prediction routes. Run them with `python -m pytest -q` from this directory. Test dependencies are not production requirements.

## Limitations

The model is trained on synthetic PaySim data and is not validated for real banking. Model scores are not guaranteed real-world fraud probabilities. Milestone 7.9.1 adds [versioned event schemas](../../docs/payment-fraud-event-contracts.md) and shared Java/Python contract tests. Opt-in Kafka transport is implemented; durable risk-only assessment persistence, bounded retries, safe DLQ and audited recovery are implemented in 7.9.3. A public inference API, runtime MLflow dependency and live cutover remain absent. High-risk
review release is implemented only in the backend through [Phase 8 audited human authority](../../docs/phase-8-completion.md); Python never executes or approves financial posting. The Python foundation does not execute payments or enable asynchronous admission; the backend contract and fraud-gate extensions are documented separately. Future integration must preserve assessment identity, fail-closed processing, transaction boundaries and the backend fraud gate; it must not treat a health check as an assessment. Load/performance testing and deployment security remain future work.

Milestone 7.9.1 contract tests read the shared JSON fixtures in
`../backend/src/test/resources/contracts/`; run from a repository checkout. Use
`securepay_fraud.events.parse_event` for bounded, duplicate-safe UTF-8 event parsing.
Legacy v1 events are explicitly unsupported by this Python runtime; missing snapshots
never receive default balances. See the contract guide for probability encoding,
request/result correlation and deployment boundaries.

## Kafka transport and durable recovery (7.9.2–7.9.3)

See the [Kafka integration guide](../../docs/python-kafka-integration.md) for environment
variables, deterministic event identity, the logical timestamp anchor, offset ordering,
readiness and graceful shutdown. `FRAUD_KAFKA_ENABLED=false` is the default. Explicit
bootstrap servers and pre-provisioned existing request/result topics are required when
enabled. The consumer processes one request at a time and commits only its exact next
offset after a positive producer delivery callback. It stops unready on failure instead
of skipping a message or generating a fallback approval. This is at-least-once delivery;
7.9.3 now adds immutable risk PostgreSQL results/outbox, durable budgets and safe DLQ recovery. See the [recovery guide](../../docs/risk-failure-recovery.md).

```sh
python -m pytest -q                 # Unit suite; no running Kafka required
python -m pytest -q -m integration  # Real disposable Kafka; local Docker required
python -m pytest -q -m 'integration or not integration'  # All tests together
```

Integration uses the existing pinned broker image and development-only Docker SDK, with
random owned containers and unused localhost ports. It does not contact the development
broker, modify a database or enable asynchronous admission. Tests require the repository's
shared backend JSON fixtures. Missing Docker is an integration-test error, not a skip.

Kafka enablement now **requires a separately provisioned/migrated risk PostgreSQL database
and application credentials**. Standalone model health with Kafka disabled needs no database.
Follow [risk setup and migrations](../../docs/risk-failure-recovery.md) before enabling transport;
never reuse the Java database or supply management credentials to the service. Run risk
migrations explicitly with `python -m app.storage.migrate`; the runtime only verifies them.

The first serialized assessment commits before publication and is reused across redelivery,
concurrent workers, restarts and model changes. Invalid input stores safe hashes/pointers,
not raw malformed bodies. Confirmed DLQ disposition can acknowledge that current record,
then the worker halts unready for intervention without processing later offsets. Publication
uncertainty for an existing assessment remains a delivery hold, never a substitute dead letter.
Known committed offset gaps fail closed; only unset groups explicitly start at retained low
watermarks. See the recovery guide for exact guarantees, retry settings and management CLI.

## Container runtime

The optional root Compose `fraud` profile provides a non-root read-only runtime,
a separate risk PostgreSQL volume and a privileged-credential-isolated migration job.
Model files are selected explicitly and mounted read-only; integrity checks remain
mandatory. No HTTP or risk database ports are published, and Java async admission
remains disabled. Follow [container setup and verification](../../docs/fraud-container-operations.md)
for external secret files, existing topic provisioning and isolated smoke tests.

## Complete payment lifecycle qualification

From the repository root, `python3 ai-service/docker/verify-payment-lifecycle.py --browser`
creates an isolated Spring/PostgreSQL/Kafka/real-model environment and exercises the
backend fraud gate plus real frontend pending/completed/rejected behavior. It never
uses development data or enables shared admission. See [verified results and controlled
activation safeguards](../../docs/phase-7-integration-review.md) for prerequisites, test
counts, financial reconciliation and pause-only rollback.

## Phase 8.7 review lifecycle integration

The existing isolated real-model harness accepts `--phase8` to verify the backend's
human-review lifecycle without introducing Python payment-writing or decision endpoints:

```sh
# From the repository root; add --backend-jar for a verified current-source build.
python3 ai-service/docker/verify-payment-lifecycle.py --phase8 --browser
```

Real REVIEW_REQUIRED results remain immutable when an authenticated administrator
approves or rejects the correlated review. The harness compares persisted risk result
bytes with financial assessment hashes, checks durable review execution/recovery and
reconciles balances, journals, audits and outbox records. All policies, fault injection
and asynchronous cutover belong only to task-owned disposable resources. The trusted
model is unchanged and asynchronous admission remains disabled by default. See the
[Phase 8 integration review](../../docs/phase-8-integration-review.md) for evidence and limits.

## Phase 9.4 image delivery

The existing digest-pinned multi-stage/non-root image is retained, with a dependency pip check.
CI builds/publishes it alongside backend/frontend only after trusted main validation. No model
or MLflow is included; approved read-only model/metadata pins remain mandatory. A live health
endpoint with readiness 503 on missing configuration is intentional fail-closed behavior.
See [container/CI operations](../../docs/containers-and-ci.md). Existing local profiles and
asynchronous-admission defaults are unchanged.

## Phase 9.5 runtime image security

The image now uses official digest-pinned Python 3.12.16 slim Trixie with unchanged ML,
Kafka and PostgreSQL requirements. Pip is build-only; both runtime installations omit it.
AMD64/ARM64 builds, verified-model compatibility and isolated Kafka/recovery checks pass.
Current scans have zero CRITICAL and 53 HIGH OS findings on each architecture; publication
remains blocked without exceptions. See the [full package/layer inventory and next steps](../../docs/fraud-container-security.md).

## Phase 9.6 internal observability

`FRAUD_METRICS_ENABLED=true` adds authenticated GET `/metrics` and requires
`METRICS_SCRAPE_TOKEN_FILE`; default health-only routing is retained otherwise. The token grants
no prediction/financial access. Prometheus instrumentation has fixed outcome/phase labels,
process and latency metrics, no amounts/IDs/probabilities. JSON logs are allowlisted and Kafka
payment correlation is scoped/restored. See [monitoring setup and privacy](../../docs/monitoring-and-observability.md)
and [temporary package exceptions](../../docs/security-exceptions.md); async admission remains off.
