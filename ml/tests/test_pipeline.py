"""Small synthetic fixtures only. Never read or overwrite the user's dataset/model artifacts."""
from dataclasses import replace
from pathlib import Path
import json
from unittest.mock import patch
import numpy as np
import pandas as pd
import pytest
from sklearn.ensemble import RandomForestClassifier
from sklearn.model_selection import TimeSeriesSplit
from src.artifacts import create_run_directory, export_artifacts, write_json
from src.calibration import calibration_folds, fit_isotonic
from src.config import FEATURES, RF_PARAMETERS, TrainingConfig
from src.evaluate import evaluate
from src.features import engineer_features, model_features
from src.preprocessing import prepare_frame
from src.threshold import select_threshold


def raw_frame():
    rows = []
    for step in range(1, 41):
        for i in range(10):
            fraud = int(i % 3 == 0)
            rows.append({"step": step, "type": "TRANSFER", "amount": (70 if fraud else 20) + i / 100,
                         "oldbalanceOrg": 100.0, "oldbalanceDest": 1000.0 + i, "isFraud": fraud})
    return pd.DataFrame(rows)


def test_selected_notebook_parameters_and_raw_features():
    assert FEATURES == ("amount", "sender_balance", "recipient_balance")
    assert RF_PARAMETERS == dict(n_estimators=500, min_samples_split=5, min_samples_leaf=2,
                                 max_features="log2", max_depth=15, class_weight="balanced", random_state=42, n_jobs=1)


def test_notebook_engineering_and_clipped_zero_balance_ratio():
    frame = pd.DataFrame({"amount": [10., 50.], "oldbalanceOrg": [0., 100.], "oldbalanceDest": [0., 25.]})
    engineered = engineer_features(frame)
    assert engineered["amount_to_balance_ratio"].tolist() == [10., .5]
    assert engineered["remaining_balance"].tolist() == [10. * -1, 50.]
    assert engineered["sender_zero_balance"].tolist() == [1, 0]
    assert engineered["recipient_zero_balance"].tolist() == [1, 0]
    assert list(frame.columns) == ["amount", "oldbalanceOrg", "oldbalanceDest"]


def test_transfer_filter_cutoffs_before_eligibility_and_no_step_overlap():
    raw = raw_frame()
    raw.loc[(raw.step > 20) & (raw.index % 10 > 2), "oldbalanceOrg"] = 1.
    raw = pd.concat([raw, pd.DataFrame([dict(step=9999, type="PAYMENT", amount=-1, oldbalanceOrg=-1, oldbalanceDest=-1, isFraud=9)])], ignore_index=True)
    result = prepare_frame(raw)
    transfer = raw[raw.type == "TRANSFER"]
    assert result.manifest["train_cutoff"] == transfer.step.quantile(.70)
    assert result.manifest["validation_cutoff"] == transfer.step.quantile(.85)
    assert result.manifest["train_cutoff"] != transfer[transfer.amount <= transfer.oldbalanceOrg].step.quantile(.70)
    assert result.train.step.max() < result.validation.step.min() < result.test.step.min()
    assert result.validation.step.max() < result.test.step.min()
    for part in (result.train, result.validation, result.test):
        assert (part.amount <= part.sender_balance).all()
        assert not part.insufficient_funds.any()
        assert part.step.is_monotonic_increasing
    assert sum(map(len, (result.train, result.validation, result.test))) == (transfer.amount <= transfer.oldbalanceOrg).sum()


def test_no_duplicate_removal_or_label_derived_feature_selection():
    raw = raw_frame()
    raw = pd.concat([raw, raw.iloc[[0]]], ignore_index=True)
    splits = prepare_frame(raw)
    assert splits.manifest["eligible_rows"] == len(raw)
    x = model_features(splits.train)
    assert list(x.columns) == list(FEATURES)
    assert "isFraud" not in x and "remaining_balance" not in x and "step" not in x


@pytest.mark.parametrize("column,value", [("amount", 0), ("amount", np.nan), ("amount", np.inf),
    ("oldbalanceOrg", -1), ("oldbalanceDest", -1), ("isFraud", 2), ("step", .5)])
def test_invalid_transfer_inputs_fail_closed(column, value):
    raw = raw_frame()
    if column == "step":
        raw[column] = raw[column].astype(float)
    raw.loc[0, column] = value
    with pytest.raises(ValueError):
        prepare_frame(raw)


def test_empty_or_missing_partitions_fail_closed():
    with pytest.raises(ValueError):
        prepare_frame(raw_frame().drop(columns="isFraud"))
    with pytest.raises(ValueError):
        prepare_frame(raw_frame().assign(step=1))
    with pytest.raises(ValueError):
        prepare_frame(raw_frame().assign(type="PAYMENT"))


def test_model_features_reject_ineligible_and_missing_fields():
    frame = engineer_features(raw_frame())
    with pytest.raises(ValueError):
        model_features(frame.drop(columns="amount"))
    with pytest.raises(ValueError):
        model_features(frame.assign(sender_balance=1))


def test_calibration_exactly_preserves_notebook_row_folds_and_only_training_rows():
    splits = prepare_frame(raw_frame()); x = model_features(splits.train); y = splits.train.isFraud
    folds = calibration_folds(x, y)
    for actual, expected in zip(folds, TimeSeriesSplit(n_splits=5).split(x)):
        np.testing.assert_array_equal(actual[0], expected[0]); np.testing.assert_array_equal(actual[1], expected[1])
        assert actual[0].max() < actual[1].min() and actual[1].max() < len(x)
    model = fit_isotonic(RandomForestClassifier(n_estimators=5, random_state=42), x, y)
    assert model.method == "isotonic" and model.ensemble is True
    assert len(model.calibrated_classifiers_) == 5


def test_single_class_calibration_fold_is_not_silently_accepted():
    with pytest.raises(ValueError, match="both classes"):
        calibration_folds(np.zeros((60, 3)), np.zeros(60))


def test_validation_threshold_rule_and_confusion_counts():
    y = [1, 1, 1, 0, 0, 0]; p = [.9, .8, .25, .3, .2, .1]
    selected = select_threshold(y, p)
    assert selected.threshold == .25
    assert selected.validation_metrics["false_negatives"] == 0
    assert selected.validation_metrics["false_positives"] == 1
    assert len(selected.table) == 19
    metrics = evaluate([0, 0, 1, 1], [.1, .7, .2, .9], .5)
    assert [metrics[k] for k in ("true_negatives", "false_positives", "false_negatives", "true_positives")] == [1, 1, 1, 1]


def test_infeasible_zero_fn_selection_stops_instead_of_using_test_labels():
    with pytest.raises(ValueError, match="zero false negatives"):
        select_threshold([0, 1], [.1, .01])


@pytest.mark.parametrize("scores", [[np.nan, .8], [-.1, .8], [.1, 1.1], [.1]])
def test_invalid_probabilities_are_rejected(scores):
    with pytest.raises(ValueError):
        evaluate([0, 1], scores, .5)


def test_artifact_exports_are_new_and_round_trip_identical(tmp_path):
    frame = prepare_frame(raw_frame()); x = model_features(frame.train); model = RandomForestClassifier(n_estimators=4, random_state=42).fit(x, frame.train.isFraud)
    old = tmp_path / "fraud_model.joblib"; old.write_bytes(b"preserved original")
    directory = create_run_directory(tmp_path)
    metadata = export_artifacts(directory, model, {"threshold": .25}, pd.DataFrame({"threshold": [.25]}), x, model.predict_proba(x)[:, 1])
    assert old.read_bytes() == b"preserved original"
    assert len(metadata["model_sha256"]) == 64
    assert json.loads((directory / "model_metadata.json").read_text())["threshold"] == .25
    with pytest.raises(FileExistsError):
        export_artifacts(directory, model, {}, pd.DataFrame(), x, model.predict_proba(x)[:, 1])
    with pytest.raises(ValueError):
        write_json(directory / "bad.json", {"bad": float("nan")})


def test_pipeline_real_mlflow_registration_and_test_mutation_cannot_change_selection(tmp_path, monkeypatch):
    from src import train
    import mlflow
    from mlflow.tracking import MlflowClient
    source = tmp_path / "paysim.csv"; raw = raw_frame(); raw.to_csv(source, index=False)
    monkeypatch.setattr(train, "create_estimator", lambda: RandomForestClassifier(n_estimators=8, random_state=42, n_jobs=1))
    config = TrainingConfig(data_path=source, output_root=tmp_path / "runs", experiment_name="Synthetic-tests", registered_model_name="Test-Fraud-Model")
    previous_tracking, previous_registry = mlflow.get_tracking_uri(), mlflow.get_registry_uri()
    first = train.run_pipeline(config)
    assert mlflow.get_tracking_uri() == previous_tracking
    assert mlflow.get_registry_uri() == previous_registry
    # Only the held-out test partition changes. Fitting/threshold results must remain exactly equal.
    cutoff = prepare_frame(raw).manifest["validation_cutoff"]
    raw.loc[raw.step > cutoff, "isFraud"] = 1 - raw.loc[raw.step > cutoff, "isFraud"]
    raw.loc[raw.step > cutoff, "oldbalanceDest"] += 500
    raw.to_csv(source, index=False)
    second = train.run_pipeline(config)
    assert first["threshold"] == second["threshold"]
    assert first["validation_metrics"] == second["validation_metrics"]
    assert first["test_metrics"]["fraud_count"] != second["test_metrics"]["fraud_count"]
    assert first["test_metrics"]["brier_score"] != second["test_metrics"]["brier_score"]
    assert first["output_directory"] != second["output_directory"]
    assert first["tracking"]["run_id"] != second["tracking"]["run_id"]
    assert second["tracking"]["registered_model_version"] == "2"
    uri = f"sqlite:///{(config.output_root / 'mlflow.db').as_posix()}"
    client = MlflowClient(tracking_uri=uri, registry_uri=uri)
    assert str(client.get_model_version_by_alias("Test-Fraud-Model", "candidate").version) == "2"
    assert client.get_run(second["tracking"]["run_id"]).info.status == "FINISHED"
    first_metadata = json.loads((Path(first["output_directory"]) / "model_metadata.json").read_text())
    second_metadata = json.loads((Path(second["output_directory"]) / "model_metadata.json").read_text())
    assert first_metadata["model_sha256"] == second_metadata["model_sha256"]
    for result in (first, second):
        path = Path(result["output_directory"])
        assert (path / "SUCCESS.json").is_file()
        metadata = json.loads((path / "model_metadata.json").read_text())
        assert metadata["test_metrics"]["false_positives"] == result["test_metrics"]["false_positives"]
        assert metadata["features"] == list(FEATURES)


def test_registry_verification_failure_never_changes_candidate_alias(tmp_path):
    from src.tracking import register_candidate
    model = RandomForestClassifier(n_estimators=2, random_state=42).fit([[1], [2], [3], [4]], [0, 0, 1, 1])
    config = TrainingConfig(registered_model_name="Test-Model")
    class Info:
        registered_model_version = "3"
        model_uri = "models:/immutable-test-version"
    class BadModel:
        def predict_proba(self, frame):
            return np.array([[0., 1.]])
    with patch("src.tracking.mlflow.sklearn.log_model", return_value=Info()), patch("src.tracking.mlflow.sklearn.load_model", return_value=BadModel()), patch("src.tracking.MlflowClient") as client:
        with pytest.raises(AssertionError):
            register_candidate(config, tmp_path, model, pd.DataFrame([[1.0]]), np.array([0.]), .25)
        client.return_value.set_registered_model_alias.assert_not_called()


def test_failed_validation_selection_never_evaluates_test_or_exports_a_candidate(tmp_path, monkeypatch):
    from src import train
    import mlflow
    source = tmp_path / "paysim.csv"; raw_frame().to_csv(source, index=False)
    config = TrainingConfig(data_path=source, output_root=tmp_path / "runs", experiment_name="Failure-test", registered_model_name="Never-registered")
    monkeypatch.setattr(train, "create_estimator", lambda: RandomForestClassifier(n_estimators=2, random_state=42))
    class ZeroScores:
        def predict_proba(self, features):
            return np.column_stack([np.ones(len(features)), np.zeros(len(features))])
    monkeypatch.setattr(train, "fit_isotonic", lambda *args: ZeroScores())
    actual_features = train.model_features
    boundary = prepare_frame(raw_frame()).manifest["validation_cutoff"]
    def guarded_features(frame):
        assert frame.step.max() <= boundary, "Test was touched before validation selection succeeded"
        return actual_features(frame)
    monkeypatch.setattr(train, "model_features", guarded_features)
    previous_tracking, previous_registry = mlflow.get_tracking_uri(), mlflow.get_registry_uri()
    with pytest.raises(ValueError, match="zero false negatives"):
        train.run_pipeline(config)
    assert mlflow.get_tracking_uri() == previous_tracking
    assert mlflow.get_registry_uri() == previous_registry
    assert not list(config.output_root.rglob("fraud_model.joblib"))
    assert not list(config.output_root.rglob("SUCCESS.json"))
    from mlflow.tracking import MlflowClient
    uri = f"sqlite:///{(config.output_root / 'mlflow.db').as_posix()}"
    client = MlflowClient(tracking_uri=uri, registry_uri=uri)
    assert client.search_registered_models() == []
    runs = client.search_runs([client.get_experiment_by_name("Failure-test").experiment_id])
    assert runs[0].info.status == "FAILED"


def test_active_mlflow_run_is_rejected_before_changing_caller_tracking_state(tmp_path):
    from src.tracking import experiment_run
    with patch("src.tracking.mlflow.active_run", return_value=object()), patch("src.tracking.mlflow.set_tracking_uri") as tracking, patch("src.tracking.mlflow.set_registry_uri") as registry:
        with pytest.raises(RuntimeError, match="active MLflow run"):
            with experiment_run(TrainingConfig(output_root=tmp_path)):
                raise AssertionError("Must not enter a caller-owned run")
        tracking.assert_not_called(); registry.assert_not_called()
