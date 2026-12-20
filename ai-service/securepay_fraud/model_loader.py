"""Verify a configured trusted byte snapshot before invoking joblib deserialization."""
from dataclasses import dataclass
from decimal import Decimal
import hashlib
import hmac
from importlib.metadata import version
import io
import json
import os
from pathlib import Path
import stat
import joblib
import numpy as np
from pydantic import BaseModel, ConfigDict, Field, StrictInt, StrictStr
from sklearn.calibration import CalibratedClassifierCV
from sklearn.ensemble import RandomForestClassifier
from sklearn.isotonic import IsotonicRegression
from sklearn.utils.validation import check_is_fitted
from .config import (FEATURE_ORDER, MAX_METADATA_BYTES, MAX_MODEL_BYTES, POSITIVE_CLASS,
                     SKLEARN_VERSION, Settings)
from .errors import FailureCode, FraudServiceError


class ModelMetadata(BaseModel):
    # Existing notebook and reusable-pipeline metadata have additional research/provenance fields.
    model_config = ConfigDict(frozen=True, extra="ignore", hide_input_in_errors=True)
    model_version: StrictStr
    features: list[StrictStr] = Field(min_length=3, max_length=3)
    positive_class: StrictInt
    threshold: Decimal = Field(gt=0, lt=1, allow_inf_nan=False)
    algorithm: StrictStr
    calibration: StrictStr
    sklearn_version: StrictStr | None = None
    versions: dict[StrictStr, StrictStr] | None = None
    model_sha256: StrictStr | None = None


@dataclass(frozen=True)
class LoadedModel:
    estimator: CalibratedClassifierCV
    model_version: str
    digest: str
    features: tuple[str, ...]
    positive_index: int
    threshold: Decimal


def _read_snapshot(path: Path, limit: int) -> bytes:
    try:
        with path.open("rb") as stream:
            if not stat.S_ISREG(os.fstat(stream.fileno()).st_mode):
                raise FraudServiceError(FailureCode.ARTIFACT_UNAVAILABLE)
            data = stream.read(limit + 1)
    except FraudServiceError:
        raise
    except (OSError, ValueError):
        raise FraudServiceError(FailureCode.ARTIFACT_UNAVAILABLE) from None
    if not data or len(data) > limit:
        raise FraudServiceError(FailureCode.ARTIFACT_TOO_LARGE)
    return data


def _unique_object(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise ValueError("Duplicate metadata key")
        result[key] = value
    return result


def _invalid_constant(value):
    raise ValueError("Nonfinite JSON constant")


def _metadata(data: bytes, settings: Settings) -> ModelMetadata:
    try:
        if settings.expected_metadata_sha256 and not hmac.compare_digest(hashlib.sha256(data).hexdigest(), settings.expected_metadata_sha256):
            raise ValueError("Metadata digest mismatch")
        parsed = json.loads(data.decode("utf-8"), object_pairs_hook=_unique_object, parse_constant=_invalid_constant)
        metadata = ModelMetadata.model_validate(parsed)
        recorded = metadata.sklearn_version
        nested = metadata.versions.get("scikit-learn") if metadata.versions else None
        if recorded and nested and recorded != nested:
            raise ValueError("Conflicting sklearn versions")
        if (recorded or nested) != SKLEARN_VERSION or version("scikit-learn") != SKLEARN_VERSION:
            raise ValueError("Unsupported sklearn serialization version")
        if metadata.model_version != settings.model_version or tuple(metadata.features) != FEATURE_ORDER:
            raise ValueError("Model version or feature contract mismatch")
        if metadata.positive_class != POSITIVE_CLASS or metadata.threshold != settings.policy_threshold:
            raise ValueError("Class or policy mismatch")
        if metadata.algorithm != "Random Forest" or metadata.calibration != "isotonic":
            raise ValueError("Wrong model family")
        if metadata.model_sha256 is not None and not hmac.compare_digest(metadata.model_sha256, settings.expected_sha256):
            raise ValueError("Conflicting artifact digest")
        return metadata
    except Exception:
        raise FraudServiceError(FailureCode.METADATA_INVALID) from None


def _compatible_model(model):
    if type(model) is not CalibratedClassifierCV:
        raise ValueError("Expected calibrated classifier")
    check_is_fitted(model, ["calibrated_classifiers_", "classes_", "n_features_in_", "feature_names_in_"])
    if model.method != "isotonic" or model.ensemble is not True or not model.calibrated_classifiers_:
        raise ValueError("Expected fitted isotonic ensemble")
    if tuple(model.feature_names_in_) != FEATURE_ORDER or model.n_features_in_ != len(FEATURE_ORDER):
        raise ValueError("Feature contract mismatch")
    classes = np.asarray(model.classes_)
    if classes.dtype.kind not in "iu" or not np.array_equal(classes, [0, 1]):
        raise ValueError("Expected binary integer class contract")
    for fold in model.calibrated_classifiers_:
        estimator = fold.estimator
        if type(estimator) is not RandomForestClassifier:
            raise ValueError("Expected Random Forest in each calibration fold")
        check_is_fitted(estimator, ["estimators_", "classes_", "n_features_in_", "feature_names_in_"])
        if tuple(estimator.feature_names_in_) != FEATURE_ORDER or estimator.n_features_in_ != len(FEATURE_ORDER):
            raise ValueError("Estimator feature contract mismatch")
        if not np.array_equal(estimator.classes_, [0, 1]) or not estimator.estimators_:
            raise ValueError("Estimator class contract mismatch")
        if not fold.calibrators or any(type(c) is not IsotonicRegression for c in fold.calibrators):
            raise ValueError("Expected isotonic calibrators")
        for calibrator in fold.calibrators:
            check_is_fitted(calibrator, ["X_thresholds_", "y_thresholds_"])


def load_trusted_model(settings: Settings) -> LoadedModel:
    metadata_bytes = _read_snapshot(settings.metadata_path, MAX_METADATA_BYTES)
    _metadata(metadata_bytes, settings)  # Reject incompatible metadata before deserializing.
    model_bytes = _read_snapshot(settings.model_path, MAX_MODEL_BYTES)
    digest = hashlib.sha256(model_bytes).hexdigest()
    if not hmac.compare_digest(digest, settings.expected_sha256):
        raise FraudServiceError(FailureCode.ARTIFACT_DIGEST_MISMATCH)
    try:
        # Load the SAME immutable bytes that were hashed, not a path that can change after verification.
        model = joblib.load(io.BytesIO(model_bytes))
        _compatible_model(model)
    except Exception:
        raise FraudServiceError(FailureCode.MODEL_INCOMPATIBLE) from None
    return LoadedModel(model, settings.model_version, digest, FEATURE_ORDER, 1, settings.policy_threshold)
