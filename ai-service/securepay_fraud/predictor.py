"""Fail-closed internal prediction using the pinned calibrated positive-class probability."""
from decimal import Decimal
import logging
from threading import Event, Lock
import numpy as np
import pandas as pd
from pydantic import ValidationError
from .errors import FailureCode, FraudServiceError
from .model_loader import LoadedModel
from .schemas import Decision, Prediction, TransferFeatures

from app import observability as obs

logger = logging.getLogger(__name__)


class Predictor:
    def __init__(self, model: LoadedModel):
        self._model = model
        self._lock = Lock()
        self._ready = Event()
        self._ready.set()

    @property
    def ready(self):
        # Health probes must never wait behind a potentially slow native inference call.
        return self._ready.is_set()

    def predict(self, inputs: TransferFeatures | dict) -> Prediction:
        started=obs.perf_counter()
        try:
            result=self._predict(inputs)
            obs.INFERENCE.labels(result.outcome.value.lower()).inc()
            return result
        except FraudServiceError:
            obs.INFERENCE.labels("failed").inc()
            raise
        finally:obs.INFERENCE_SECONDS.observe(obs.perf_counter()-started)

    def _predict(self, inputs: TransferFeatures | dict) -> Prediction:
        # Revalidate even prebuilt/model_construct instances; never rely only on type annotations.
        try:
            values = {name: getattr(inputs, name, None) for name in TransferFeatures.model_fields} if isinstance(inputs, TransferFeatures) else inputs
            validated = TransferFeatures.model_validate(values)
        except (ValidationError, TypeError, ValueError):
            raise FraudServiceError(FailureCode.INVALID_INPUT) from None
        # The verified training pipeline excludes amount > sender balance.
        if validated.amount > validated.sender_balance:
            raise FraudServiceError(FailureCode.UNSUPPORTED_INPUT)
        with self._lock:
            if not self._ready.is_set():
                raise FraudServiceError(FailureCode.NOT_READY)
            try:
                # Monetary values stay Decimal until conversion at this ML-only boundary.
                frame = pd.DataFrame([[float(getattr(validated, name)) for name in self._model.features]],
                                     columns=list(self._model.features), dtype=np.float64)
                if not np.isfinite(frame.to_numpy()).all():
                    raise ValueError("Invalid numeric features")
                scores = np.asarray(self._model.estimator.predict_proba(frame), dtype=np.float64)
                if scores.shape != (1, 2) or not np.isfinite(scores).all() or (scores < 0).any() or (scores > 1).any():
                    raise ValueError("Invalid model probabilities")
                if not np.isclose(scores.sum(), 1.0, atol=1e-8, rtol=0):
                    raise ValueError("Invalid probability mass")
                score = float(scores[0, self._model.positive_index])
                decision = Decision.REVIEW_REQUIRED if Decimal(str(score)) >= self._model.threshold else Decision.LOW_RISK
                return Prediction(outcome=decision, risk_score=score, threshold=self._model.threshold,
                                  model_version=self._model.model_version, model_sha256=self._model.digest)
            except Exception:
                self._ready.clear()
                logger.error("Fraud inference unavailable code=%s", FailureCode.INFERENCE_FAILED.value)
                raise FraudServiceError(FailureCode.INFERENCE_FAILED) from None
