import hashlib
import json
from decimal import Decimal

import joblib
import numpy as np
import pandas as pd
import pytest
from sklearn.calibration import CalibratedClassifierCV
from sklearn.ensemble import RandomForestClassifier

from securepay_fraud.config import FEATURE_ORDER, Settings
from securepay_fraud.model_loader import LoadedModel


@pytest.fixture(scope="session")
def fitted_model():
    rng = np.random.default_rng(42)
    values = rng.uniform(0, 100, size=(100, 3))
    frame = pd.DataFrame(values, columns=FEATURE_ORDER)
    labels = (values[:, 0] > 50).astype(int)
    return CalibratedClassifierCV(
        RandomForestClassifier(n_estimators=5, random_state=42, n_jobs=1),
        method="isotonic", cv=2, ensemble=True,
    ).fit(frame, labels)


@pytest.fixture
def artifact(tmp_path, fitted_model):
    model_path = tmp_path / "model.joblib"
    joblib.dump(fitted_model, model_path)
    metadata_path = tmp_path / "metadata.json"
    metadata_path.write_text(json.dumps({
        "model_version": "1.0.0", "features": list(FEATURE_ORDER), "positive_class": 1,
        "threshold": 0.25, "algorithm": "Random Forest", "calibration": "isotonic",
        "sklearn_version": "1.10.0",
    }))
    return Settings(model_path=model_path, metadata_path=metadata_path,
                    expected_sha256=hashlib.sha256(model_path.read_bytes()).hexdigest(),
                    model_version="1.0.0")


class ProbabilityModel:
    def __init__(self, probabilities):
        self.probabilities = probabilities
        self.calls = 0
        self.frame = None

    def predict_proba(self, frame):
        self.calls += 1
        self.frame = frame
        if isinstance(self.probabilities, Exception):
            raise self.probabilities
        return self.probabilities

    def predict(self, frame):
        raise AssertionError("Class predictions must never be used")


@pytest.fixture
def bundle_factory():
    def create(probabilities=((0.75, 0.25),)):
        return LoadedModel(ProbabilityModel(probabilities), "1.0.0", "a" * 64,
                           FEATURE_ORDER, 1, Decimal("0.25"))
    return create


@pytest.fixture(autouse=True)
def disable_kafka_environment(monkeypatch):
    # Unit tests must not inherit an opt-in to a developer's real broker.
    monkeypatch.setenv("FRAUD_KAFKA_ENABLED", "false")
