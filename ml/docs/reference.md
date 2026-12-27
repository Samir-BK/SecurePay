# Reusable offline fraud-model training

> Detailed reference, including milestone history. Statements dated to a milestone describe
> that time. For an overview and quick start, see the [README](../README.md).

The pipeline extracts the selected methodology from the three existing
[notebooks](../notebooks/03_model_training.ipynb). It trains an offline PaySim candidate;
it does not serve predictions, publish Kafka decisions, write financial data, seed an
approved policy, or enable asynchronous admission.

## Run

Use an environment with the notebook dependencies installed. From the repository root:

```sh
cd ml
python -m pip install -r requirements.txt
python -m src.train
python -m pytest -q
```

The default input is `ml/data/raw/paysim.csv`; supply the existing raw dataset yourself.
It is not downloaded or committed. Do not pass an already-filtered eligible CSV as raw
input: the cutoff distribution must include all TRANSFER rows before eligibility filtering.
Paths are resolved from this package's location, with no machine-specific directories.
Explicit relative CLI paths are resolved from your current working directory.

```sh
python -m src.train --data data/raw/paysim.csv --output-root artifacts/pipeline-runs
python -m src.train --help
```

The run prints JSON containing the output directory, selected threshold, validation/test
metrics, dynamic MLflow run ID and registered candidate version. No hyperparameter search
is performed. Training uses the selected Random Forest only; the exploratory benchmark,
ablation, XGBoost and search experiments remain in the notebooks.

## Modules

| Module                                   | Responsibility                                                               |
| ---------------------------------------- | ---------------------------------------------------------------------------- |
| [config.py](../src/config.py)               | Portable paths, selected features/RF parameters, names and limitations.      |
| [preprocessing.py](../src/preprocessing.py) | Raw validation, TRANSFER filtering, chronology, cutoffs and eligible splits. |
| [features.py](../src/features.py)           | Notebook candidate engineering; strict three-feature model input contract.   |
| [train.py](../src/train.py)                 | Orchestration and `python -m src.train` CLI.                                 |
| [evaluate.py](../src/evaluate.py)           | Pure probability/threshold evaluation with computed confusion counts.        |
| [calibration.py](../src/calibration.py)     | Training-only isotonic ensemble and explicit chronological row-fold checks.  |
| [threshold.py](../src/threshold.py)         | Validation-only zero-FN threshold rule; no silent fallback.                  |
| [tracking.py](../src/tracking.py)           | MLflow run/metrics/model registration, verification and candidate alias.     |
| [artifacts.py](../src/artifacts.py)         | Unique run directories, hashes, export and reload verification.              |
| [**init**.py](../src/__init__.py)           | Package marker; importing it does not train a model.                         |

## Preserved methodology and leakage boundaries

1. [Notebook 01](../notebooks/01_data_exploration.ipynb) explores PaySim and identifies TRANSFER
   scope. [Notebook 02](../notebooks/02_preprocessing.ipynb) supplies preprocessing: select
   `step`, `type`, `amount`, `oldbalanceOrg`, `oldbalanceDest`, `isFraud`; retain TRANSFER;
   validate missing/nonfinite values, binary labels and monetary inputs. No duplicate
   rows are silently removed.
2. Rename origin/destination balances to `sender_balance`/`recipient_balance`. Preserve
   amount/balance ratio with denominator clipped to 1, remaining balance, zero-balance
   flags and the insufficient-funds diagnostic. These calculations are row-local and
   never use labels. Sort by step exactly as the notebook does.
3. Calculate 70th/85th percentile step cutoffs on **all** transfers, then retain eligible
   `amount <= sender_balance` rows and apply those original cutoffs. Whole steps stay in
   one outer partition: train `<= first`, validation `> first and <= second`, test `> second`.
   No shuffling, resampling, scaling or supervised transformation is added.
4. [Notebook 03](../notebooks/03_model_training.ipynb) ultimately selects only `amount`,
   `sender_balance`, `recipient_balance`, in that order. Labels, step, ratio, remaining
   balance and zero-balance flags are excluded from model fitting, even though candidate
   engineered features are preserved in preprocessing.
5. Reuse the selected RF configuration: 500 trees, max depth 15, minimum split 5,
   minimum leaf 2, `max_features="log2"`, `class_weight="balanced"`, seed 42, `n_jobs=1`.
   Fit the selected base estimator on training only; its clones form the calibrated model.
   The previous 30-candidate/5-fold search is not repeated.
6. Preserve `CalibratedClassifierCV(method="isotonic", ensemble=True)` with five
   `TimeSeriesSplit` folds **inside training rows only**. Row folds are disjoint and ordered;
   materializing the same fold indices adds checks that both classes exist. No validation
   or test rows fit an estimator or calibrator.
7. On validation probabilities, preserve the notebook's exact `np.arange(0.05, 1.0, 0.05)`
   grid and `score >= threshold` decision. Among zero-false-negative thresholds, maximize
   precision then minimize review rate. If none qualifies, fail without exporting or
   promoting a model. Do not choose a fallback using test labels.
8. Freeze the threshold before accessing the held-out test features/labels for final
   evaluation. Test predictions are reused only for serialization consistency verification,
   not parameter/calibration/threshold selection. Registry verification uses validation
   input examples. Tests mutate held-out features/labels and verify the trained model hash,
   validation metrics and threshold remain unchanged.

The notebook's calibration folds are row-based, unlike its earlier step-grouped search
folds. Equal-step rows can therefore span an internal calibration boundary; this limitation
is preserved and disclosed, not silently changed. Outer train/validation/test step ranges
are strictly disjoint. Validation is reused for threshold tuning, so its metrics are
selection metrics. The notebook test set has already been inspected: this reproduction
is not new independent evidence of real-world generalization.

## MLflow and safe output ownership

The default tracking **and registry** store is a pipeline-owned SQLite database at
`artifacts/pipeline-runs/mlflow.db`, with MLflow artifacts under the same output root.
The default experiment is `SecurePay-Fraud-Detection`, registered name
`SecurePay-Fraud-Model`, alias `candidate`. IDs and registry versions come from the actual
run/registration; no saved notebook run ID is reused. Logical model version defaults to
`1.0.0` and can be set with `--model-version`; it is separate from the registry version.

The default deliberately does not inherit ambient tracking/registry URIs or contact the
notebooks' existing MLflow server. Opt in explicitly to an existing server/namespace:

```sh
python -m src.train --tracking-uri https://your-mlflow-server \
  --experiment-name SecurePay-Fraud-Detection \
  --registered-model-name SecurePay-Fraud-Model
```

For remote experiments, the server chooses its artifact store; no client machine's file
path is assigned to it. Standard MLflow authentication configuration applies; do not put
credentials into command-line URIs. An explicit existing namespace receives a **new model
version** and its `candidate` alias moves after version verification; historical versions
are retained. The alias denotes an offline candidate, not approved fraud policy or production.
The reusable API rejects a caller-owned active MLflow run before changing URI state and
restores previous tracking/registry settings on success or failure.

A local UI is optional; choose a free port, without stopping an existing notebook server:

```sh
mlflow ui --host 127.0.0.1 --port 5002 \
  --backend-store-uri sqlite:///artifacts/pipeline-runs/mlflow.db
```

Each invocation creates a unique UTC/UUID output subdirectory. Existing notebook files,
processed CSVs, `artifacts/fraud_model.joblib` and `artifacts/model_metadata.json` are not
rewritten. Generated outputs remain ignored by Git.

| Output                      | Contents                                                                                                                                                            |
| --------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| `fraud_model.joblib`        | Trained isotonic calibrated ensemble; reload probabilities verified exactly.                                                                                        |
| `model_metadata.json`       | Ordered features, selected threshold, full RF parameters, versions, source/notebook hashes, split manifest, validation/test metrics, model SHA-256 and limitations. |
| `validation_thresholds.csv` | All 19 validation candidates and their computed confusion counts/metrics.                                                                                           |
| `split_manifest.json`       | Filtering rule, original cutoffs and partition counts/time ranges.                                                                                                  |
| `tracking.json`             | Actual run ID, registered version and model/candidate URIs.                                                                                                         |
| `SUCCESS.json`              | Written only after the MLflow run closes successfully and registration/alias verification passes.                                                                   |

Failed runs may retain partial files for investigation; do not treat a directory without
`SUCCESS.json` as a completed run. Registration reloads the immutable new version before
updating the alias and verifies the alias resolves to the same probabilities. Do not load
untrusted joblib/cloudpickle files. Local MLflow file artifact URIs are resolved runtime
paths; moving a tracking database between machines requires migrating its artifact store.

Use the metadata threshold rather than the classifier's default `.predict()` cutoff:

```python
import json
from pathlib import Path
import joblib
import pandas as pd

run_dir = Path("artifacts/pipeline-runs/YOUR_SUCCESSFUL_RUN_DIRECTORY")
metadata = json.loads((run_dir / "model_metadata.json").read_text())
model = joblib.load(run_dir / "fraud_model.joblib")
inputs = pd.DataFrame([[50.0, 5000.0, 2000.0]], columns=metadata["features"])
probabilities = model.predict_proba(inputs)[:, 1]
review_flags = probabilities >= metadata["threshold"]
```

MLflow's pyfunc model is explicitly logged with `predict_proba`, giving two class columns;
apply the stored threshold to class 1. This avoids the notebook registration's default
class prediction at 0.5 while preserving its underlying sklearn model/probabilities.

## Verified execution

The final CLI run regenerated these notebook-equivalent eligible splits:

| Split      | Rows   | Step range | Fraud rows |
| ---------- | ------ | ---------- | ---------- |
| Train      | 17,515 | 1–325      | 1,817      |
| Validation | 2,829  | 326–379    | 280        |
| Test       | 5,053  | 380–743    | 1,995      |

Cutoffs are 325/379 from 532,909 original TRANSFER rows, with 25,397 eligible rows.
All regenerated eligible rows, columns and order matched the saved notebook CSVs within
numeric CSV round-trip tolerance. All **5,053 held-out probability vectors exactly matched**
the trusted verified notebook model; original notebooks/artifacts/CSVs remained byte-identical.

Selected threshold: **0.25**. Validation precision 0.921053, recall 1.0, false positives 24,
false negatives 0. Final held-out results reproduce the recorded notebook metrics:

| Metric            | Value                |
| ----------------- | -------------------- |
| Precision         | 0.9692832765         |
| Recall            | 0.9964912281         |
| F1                | 0.9826989619         |
| ROC-AUC           | 0.9972163896         |
| Average precision | 0.9948295189         |
| Brier score       | 0.0148630458         |
| Log loss          | 0.0652778237         |
| Review rate       | 0.4058974866         |
| TN / FP / FN / TP | 2995 / 63 / 7 / 1988 |

Validation used Python 3.12.16, sklearn 1.10.0, numpy 2.5.5, pandas 3.1.2,
joblib 1.6.0, MLflow 3.18.2 and pytest 9.2.0. The existing broad requirements remain,
with the directly used joblib dependency made explicit; versions are recorded per model.
Reproducing in a different dependency environment may change results.

The targeted suite passed **26 tests**. It covers feature/filter/split contracts, malformed
inputs, fold ownership, zero-FN selection, computed confusion counts, immutable output
ownership, exact export reload, real SQLite MLflow registration/alias, active-run/context
protection, failed-selection non-promotion and held-out-data mutation invariance.
MLflow emits upstream SQLAlchemy/pandas deprecation warnings and trusted-pickle advisories;
these were not suppressed. Backend/frontend suites were not rerun: their code/configuration
is unchanged.

There is no statistical-method deviation from the selected notebook model. Operational
changes are unique outputs, raw-data reconstruction, input/fold validation, provenance,
dynamically owned MLflow runs/registration and probability-valued pyfunc export. Exploration,
comparison plots, ablation and search remain notebook research rather than being rerun here.

PaySim is synthetic and has account-draining shortcuts and changing class prevalence.
The model is not validated for real banking. Runtime scoring receives its balance features from
the versioned `PaymentRequested.v2` event; this offline pipeline changes no backend behavior.

## Offline CI validation — Phase 9.4

`requirements-ci.txt` pins the lean, verified Python 3.12 stack for synthetic pipeline tests;
CI runs pytest without downloading PaySim, executing notebooks, replacing verified artifacts
or promoting a production model. The notebook/development requirements remain unchanged.
See [CI and image-delivery boundaries](../../docs/containers-and-ci.md).
