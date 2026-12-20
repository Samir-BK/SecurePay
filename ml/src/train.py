"""Run from ml/: python -m src.train. No hyperparameter search or test-based selection."""
import argparse
from datetime import datetime, timezone
from importlib.metadata import version
import json
from pathlib import Path
import platform
import mlflow
from sklearn.ensemble import RandomForestClassifier
from .artifacts import create_run_directory, export_artifacts, sha256, write_json
from .calibration import fit_isotonic
from .config import FEATURES, LIMITATIONS, ML_ROOT, RF_PARAMETERS, TARGET, TrainingConfig
from .evaluate import evaluate
from .features import model_features
from .preprocessing import load_splits
from .threshold import select_threshold
from .tracking import experiment_run, log_selection, register_candidate


def create_estimator():
    return RandomForestClassifier(**RF_PARAMETERS)


def run_pipeline(config: TrainingConfig):
    # The source hash is checked again after reading; do not silently train from a changing input.
    source_hash = sha256(config.data_path)
    splits = load_splits(config.data_path)
    if sha256(config.data_path) != source_hash:
        raise ValueError("Source dataset changed while being read")
    x_train, x_val = model_features(splits.train), model_features(splits.validation)
    directory = create_run_directory(config.output_root)
    with experiment_run(config) as run_id:
        base = create_estimator().fit(x_train, splits.train[TARGET])
        model = fit_isotonic(base, x_train, splits.train[TARGET])
        validation_scores = model.predict_proba(x_val)[:, 1]
        selection = select_threshold(splits.validation[TARGET], validation_scores)
        # Freeze the decision using validation BEFORE accessing test features/labels for evaluation.
        log_selection(base.get_params(), FEATURES, selection.validation_metrics, selection.threshold)
        x_test = model_features(splits.test)
        test_scores = model.predict_proba(x_test)[:, 1]
        test_metrics = evaluate(splits.test[TARGET], test_scores, selection.threshold)
        metadata = {
            "model_name": "SecurePay Fraud Detection", "model_version": config.model_version,
            "algorithm": "Random Forest", "calibration": "isotonic", "threshold": selection.threshold,
            "features": list(FEATURES), "positive_class": 1, "dataset": "PaySim", "dataset_sha256": source_hash,
            "created_at": datetime.now(timezone.utc).isoformat(), "hyperparameters": base.get_params(),
            "calibration_cv": "TimeSeriesSplit(n_splits=5), chronological training rows only, ensemble=True",
            "split_manifest": splits.manifest, "validation_metrics": selection.validation_metrics,
            "test_metrics": test_metrics, "mlflow_run_id": run_id, "limitations": LIMITATIONS,
            "versions": {p: version(p) for p in ("scikit-learn", "numpy", "pandas", "joblib", "mlflow")},
            "python_version": platform.python_version(),
            "notebook_sha256": {p.name: sha256(p) for p in sorted((ML_ROOT / "notebooks").glob("*.ipynb"))},
        }
        metadata = export_artifacts(directory, model, metadata, selection.table, x_test, test_scores)
        write_json(directory / "split_manifest.json", splits.manifest)
        mlflow.log_metrics({"test_" + k: v for k, v in test_metrics.items()})
        for name in ("model_metadata.json", "split_manifest.json", "validation_thresholds.csv"):
            mlflow.log_artifact(str(directory / name))
        tracking = register_candidate(config, directory, model, x_val.head(5), validation_scores[:5], selection.threshold)
    write_json(directory / "SUCCESS.json", {"run_id": run_id, "model_sha256": metadata["model_sha256"], "registered_model_version": tracking["registered_model_version"]})
    result = {"output_directory": str(directory), "threshold": selection.threshold,
              "validation_metrics": selection.validation_metrics, "test_metrics": test_metrics, "tracking": tracking}
    return result


def main(argv=None):
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--data", type=Path, default=TrainingConfig.data_path)
    parser.add_argument("--output-root", type=Path, default=TrainingConfig.output_root)
    parser.add_argument("--tracking-uri", help="Explicit tracking/registry store; defaults to a pipeline-owned local SQLite store")
    parser.add_argument("--experiment-name", default=TrainingConfig.experiment_name)
    parser.add_argument("--registered-model-name", default=TrainingConfig.registered_model_name)
    parser.add_argument("--model-version", default=TrainingConfig.model_version)
    args = parser.parse_args(argv)
    result = run_pipeline(TrainingConfig(args.data.resolve(), args.output_root.resolve(), args.tracking_uri,
                                        args.experiment_name, args.registered_model_name, args.model_version))
    print(json.dumps(result, indent=2, allow_nan=False))
    return result

if __name__ == "__main__":
    main()
