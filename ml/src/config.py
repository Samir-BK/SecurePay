"""Selected notebook configuration; no model search and no machine-specific paths."""
from dataclasses import dataclass
from pathlib import Path

ML_ROOT = Path(__file__).resolve().parents[1]
FEATURES = ("amount", "sender_balance", "recipient_balance")
TARGET = "isFraud"
RF_PARAMETERS = {
    "n_estimators": 500,
    "min_samples_split": 5,
    "min_samples_leaf": 2,
    "max_features": "log2",
    "max_depth": 15,
    "class_weight": "balanced",
    "random_state": 42,
    "n_jobs": 1,
}
LIMITATIONS = [
    "Trained on synthetic PaySim data; not validated for real-world banking",
    "Dataset contains fraud-generation shortcuts",
    "Fraud prevalence differs across chronological splits",
    "Scores may not reflect real-world fraud probabilities",
    "Notebook calibration uses chronological row folds; equal-step rows can span a fold boundary",
    "Validation is reused for threshold tuning; validation metrics are selection metrics",
    "This offline model does not enable asynchronous admission or approve ledger posting",
]

@dataclass(frozen=True)
class TrainingConfig:
    data_path: Path = ML_ROOT / "data/raw/paysim.csv"
    output_root: Path = ML_ROOT / "artifacts/pipeline-runs"
    tracking_uri: str | None = None
    experiment_name: str = "SecurePay-Fraud-Detection"
    registered_model_name: str = "SecurePay-Fraud-Model"
    model_version: str = "1.0.0"
