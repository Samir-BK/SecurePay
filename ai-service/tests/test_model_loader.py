import hashlib
import io
import json
from copy import deepcopy

import joblib
import pytest
from sklearn.calibration import CalibratedClassifierCV

from securepay_fraud import model_loader
from securepay_fraud.config import FEATURE_ORDER
from securepay_fraud.errors import FailureCode, FraudServiceError
from securepay_fraud.model_loader import load_trusted_model


def update_metadata(artifact, changes):
    metadata = json.loads(artifact.metadata_path.read_text())
    metadata.update(changes)
    artifact.metadata_path.write_text(json.dumps(metadata))


def test_verified_calibrated_random_forest_loads(artifact):
    loaded = load_trusted_model(artifact)
    assert isinstance(loaded.estimator, CalibratedClassifierCV)
    assert loaded.features == FEATURE_ORDER
    assert loaded.positive_index == 1
    assert loaded.digest == artifact.expected_sha256


def test_new_pipeline_metadata_supported_and_optional_metadata_pin(artifact):
    metadata = json.loads(artifact.metadata_path.read_text())
    del metadata["sklearn_version"]
    metadata.update(versions={"scikit-learn": "1.10.0"}, model_sha256=artifact.expected_sha256)
    artifact.metadata_path.write_text(json.dumps(metadata))
    settings = artifact.model_copy(update={"expected_metadata_sha256": hashlib.sha256(artifact.metadata_path.read_bytes()).hexdigest()})
    assert load_trusted_model(settings).digest == settings.expected_sha256
    artifact.metadata_path.write_text(artifact.metadata_path.read_text() + " ")
    with pytest.raises(FraudServiceError) as failure:
        load_trusted_model(settings)
    assert failure.value.code == FailureCode.METADATA_INVALID


def test_digest_checked_before_deserialization(artifact, monkeypatch):
    monkeypatch.setattr(joblib, "load", lambda _: pytest.fail("Deserialization must not happen"))
    artifact.model_path.write_bytes(artifact.model_path.read_bytes() + b"tampered")
    with pytest.raises(FraudServiceError) as failure:
        load_trusted_model(artifact)
    assert failure.value.code == FailureCode.ARTIFACT_DIGEST_MISMATCH


@pytest.mark.parametrize("changes", [{"model_version": "2.0.0"}, {"features": list(reversed(FEATURE_ORDER))},
    {"positive_class": 0}, {"positive_class": True}, {"threshold": 0.5}, {"threshold": "NaN"},
    {"algorithm": "Unknown"}, {"calibration": "sigmoid"}, {"sklearn_version": "0.0.0"},
    {"versions": {"scikit-learn": "0.0.0"}}, {"model_sha256": "b" * 64}])
def test_metadata_mismatch_before_deserialization(artifact, changes, monkeypatch):
    update_metadata(artifact, changes)
    monkeypatch.setattr(joblib, "load", lambda _: pytest.fail("Unverified metadata must not deserialize"))
    with pytest.raises(FraudServiceError) as failure:
        load_trusted_model(artifact)
    assert failure.value.code == FailureCode.METADATA_INVALID


@pytest.mark.parametrize("raw", ['{}', '{"threshold": NaN}', '{"x":1,"x":2}', '[]', 'not json'])
def test_invalid_metadata(artifact, raw):
    artifact.metadata_path.write_text(raw)
    with pytest.raises(FraudServiceError) as failure:
        load_trusted_model(artifact)
    assert failure.value.code == FailureCode.METADATA_INVALID


def test_runtime_version_mismatch(artifact, monkeypatch):
    monkeypatch.setattr(model_loader, "version", lambda _: "0.0.0")
    with pytest.raises(FraudServiceError) as failure:
        load_trusted_model(artifact)
    assert failure.value.code == FailureCode.METADATA_INVALID


def test_hashed_snapshot_used_even_when_path_changes(artifact, monkeypatch):
    real_load = joblib.load
    def replacing_load(snapshot):
        assert isinstance(snapshot, io.BytesIO)
        assert hashlib.sha256(snapshot.getvalue()).hexdigest() == artifact.expected_sha256
        artifact.model_path.write_bytes(b"replaced after verification")
        return real_load(snapshot)
    monkeypatch.setattr(joblib, "load", replacing_load)
    assert load_trusted_model(artifact).digest == artifact.expected_sha256


@pytest.mark.parametrize("kind", ["plain", "unfitted", "sigmoid", "feature_order", "classes"])
def test_incompatible_model_fails_closed(artifact, fitted_model, kind):
    model = deepcopy(fitted_model)
    if kind == "plain":
        model = {"not": "a model"}
    elif kind == "unfitted":
        model = CalibratedClassifierCV(method="isotonic")
    elif kind == "sigmoid":
        model.method = "sigmoid"
    elif kind == "feature_order":
        model.feature_names_in_ = list(reversed(FEATURE_ORDER))
    else:
        model.classes_ = [1, 0]
    joblib.dump(model, artifact.model_path)
    settings = artifact.model_copy(update={"expected_sha256": hashlib.sha256(artifact.model_path.read_bytes()).hexdigest()})
    with pytest.raises(FraudServiceError) as failure:
        load_trusted_model(settings)
    assert failure.value.code == FailureCode.MODEL_INCOMPATIBLE


def test_corrupt_verified_bytes_fail_closed(artifact):
    artifact.model_path.write_bytes(b"corrupt artifact")
    settings = artifact.model_copy(update={"expected_sha256": hashlib.sha256(artifact.model_path.read_bytes()).hexdigest()})
    with pytest.raises(FraudServiceError) as failure:
        load_trusted_model(settings)
    assert failure.value.code == FailureCode.MODEL_INCOMPATIBLE


@pytest.mark.parametrize("kind", ["missing", "directory", "empty", "oversized"])
def test_bounded_file_reads(artifact, kind, monkeypatch):
    if kind == "missing":
        artifact.model_path.unlink()
    elif kind == "directory":
        artifact.model_path.unlink()
        artifact.model_path.mkdir()
    elif kind == "empty":
        artifact.model_path.write_bytes(b"")
    else:
        monkeypatch.setattr(model_loader, "MAX_MODEL_BYTES", 4)
    with pytest.raises(FraudServiceError) as failure:
        load_trusted_model(artifact)
    assert failure.value.code in {FailureCode.ARTIFACT_UNAVAILABLE, FailureCode.ARTIFACT_TOO_LARGE}
    assert str(artifact.model_path) not in str(failure.value)
