# SecurePay model training

Offline training for the fraud model: three exploration notebooks and a reproducible
pipeline. Nothing here runs in production.

Python 3.12 · pandas · scikit-learn · MLflow · Jupyter

[Back to the main README](../README.md) · [Fraud service](../ai-service/README.md)

## Pipeline

```mermaid
flowchart LR
    A[PaySim data] --> B[Keep transfers]
    B --> C[Split by time]
    C --> D[Train Random Forest]
    D --> E[Calibrate probabilities]
    E --> F[Pick threshold on validation]
    F --> G[Test once]
    G --> H[Model file, metadata, MLflow]
```

The data is split by time, not shuffled, so the model is tested on later transactions than it
learned from. The threshold is chosen on validation data, never on test data.

## Results

Random Forest with isotonic calibration, threshold **0.25**, on 5,053 held-out transfers:

| Precision | Recall | F1 | ROC-AUC | Review rate |
| --- | --- | --- | --- | --- |
| 0.969 | 0.996 | 0.983 | 0.997 | 40.6% |

**Read these with care.** PaySim is synthetic and has shortcuts (fraud tends to empty the
account), and the test period has far more fraud than the training period. These numbers do
not predict real-world performance.

## Folder layout

```text
notebooks/   01 exploration, 02 preprocessing, 03 model training
src/         Reproducible training pipeline
tests/       Pipeline tests on synthetic fixtures
artifacts/   Model output (not in Git)
data/        PaySim input (not in Git)
```

## Run it

Download the PaySim dataset yourself and save it as `ml/data/raw/paysim.csv`.

```sh
cd ml
pip install -r requirements.txt
python -m src.train          # writes a new run under artifacts/pipeline-runs/
python -m pytest -q          # tests; no dataset needed
```

A run never overwrites the model used by the fraud service.

## Read more

- [Detailed reference](docs/reference.md): method, leakage safeguards, MLflow, outputs
