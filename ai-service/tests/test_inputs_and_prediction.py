from decimal import Decimal

import numpy as np
import pytest
from pydantic import ValidationError

from securepay_fraud.config import FEATURE_ORDER, MAX_MONEY, Settings
from securepay_fraud.errors import FailureCode, FraudServiceError
from securepay_fraud.predictor import Predictor
from securepay_fraud.schemas import Decision, TransferFeatures

VALID = {"amount": "1.00", "sender_balance": "1.00", "recipient_balance": "0.00"}


@pytest.mark.parametrize("field", FEATURE_ORDER)
@pytest.mark.parametrize("value", ["NaN", "Infinity", "-Infinity", float("nan"), float("inf"),
                                   "-0.01", "0.001", "100000000000000000.00", True, None, [], "invalid"])
def test_invalid_money(field, value):
    with pytest.raises(ValidationError):
        TransferFeatures.model_validate({**VALID, field: value})


def test_exact_money_and_zero_balances():
    features = TransferFeatures(amount="99999999999999999.99", sender_balance=0, recipient_balance="0.00")
    assert features.amount == MAX_MONEY
    assert isinstance(features.amount, Decimal)
    assert features.sender_balance == 0
    assert "99999999999999999.99" not in repr(features)


@pytest.mark.parametrize("values", [{**VALID, "amount": 0}, {**VALID, "extra": "secret"},
                                    {"amount": 1}, {}])
def test_positive_amount_and_closed_contract(values):
    with pytest.raises(ValidationError):
        TransferFeatures.model_validate(values)


@pytest.mark.parametrize("score,expected", [(0, Decision.LOW_RISK), (0.249999999, Decision.LOW_RISK),
                                            (0.25, Decision.REVIEW_REQUIRED), (1, Decision.REVIEW_REQUIRED)])
def test_probability_threshold_and_feature_order(bundle_factory, score, expected):
    bundle = bundle_factory([[1 - score, score]])
    result = Predictor(bundle).predict(VALID)
    assert result.outcome == expected
    assert result.risk_score == score
    assert result.threshold == Decimal("0.25")
    assert result.model_version == "1.0.0"
    assert result.model_sha256 == "a" * 64
    assert tuple(bundle.estimator.frame.columns) == FEATURE_ORDER
    assert bundle.estimator.frame.to_numpy().tolist() == [[1.0, 1.0, 0.0]]
    assert bundle.estimator.frame.to_numpy().dtype == np.float64


@pytest.mark.parametrize("probabilities", [[], [[0.75]], [[0.75, 0.25, 0]], [[0.75, 0.25], [0.75, 0.25]],
                                           [[float("nan"), 0.25]], [[0.75, float("inf")]],
                                           [[-0.1, 1.1]], [[0.1, 0.1]], RuntimeError("private/path secret")])
def test_inference_failure_never_approves_and_latches_unready(bundle_factory, probabilities, caplog):
    predictor = Predictor(bundle_factory(probabilities))
    with pytest.raises(FraudServiceError) as failure:
        predictor.predict(VALID)
    assert failure.value.code == FailureCode.INFERENCE_FAILED
    assert not predictor.ready
    with pytest.raises(FraudServiceError) as failure:
        predictor.predict(VALID)
    assert failure.value.code == FailureCode.NOT_READY
    assert "private/path" not in caplog.text
    assert "secret" not in caplog.text


def test_invalid_input_revalidated_without_poisoning_model(bundle_factory):
    bundle = bundle_factory()
    predictor = Predictor(bundle)
    bypass = TransferFeatures.model_construct(amount=Decimal("-1"), sender_balance=0, recipient_balance=0)
    with pytest.raises(FraudServiceError) as failure:
        predictor.predict(bypass)
    assert failure.value.code == FailureCode.INVALID_INPUT
    assert predictor.ready
    assert bundle.estimator.calls == 0
    assert predictor.predict(VALID).outcome == Decision.REVIEW_REQUIRED


def test_explicit_environment_configuration(monkeypatch, artifact):
    for key in list(__import__("os").environ):
        if key.startswith("FRAUD_"):
            monkeypatch.delenv(key)
    with pytest.raises(ValidationError):
        Settings.from_environment()
    for key, value in {"FRAUD_MODEL_PATH": artifact.model_path, "FRAUD_METADATA_PATH": artifact.metadata_path,
                       "FRAUD_EXPECTED_SHA256": artifact.expected_sha256, "FRAUD_MODEL_VERSION": "1.0.0"}.items():
        monkeypatch.setenv(key, str(value))
    assert Settings.from_environment() == artifact
    monkeypatch.setenv("FRAUD_POLICY_THRESHOLD", "0.5")
    with pytest.raises(ValidationError):
        Settings.from_environment()


@pytest.mark.parametrize("changes", [{"expected_sha256": ""}, {"expected_sha256": "G" * 64},
                                     {"policy_threshold": "0.5"}, {"policy_threshold": "NaN"},
                                     {"model_version": ""}, {"expected_metadata_sha256": "bad"}])
def test_configuration_has_no_permissive_fallback(artifact, changes):
    with pytest.raises(ValidationError):
        Settings.model_validate({**artifact.model_dump(), **changes})


def test_unsupported_training_domain_cannot_receive_low_risk(bundle_factory):
    bundle = bundle_factory([[1.0, 0.0]])
    predictor = Predictor(bundle)
    with pytest.raises(FraudServiceError) as failure:
        predictor.predict({"amount": "1.00", "sender_balance": "0.00", "recipient_balance": "0.00"})
    assert failure.value.code == FailureCode.UNSUPPORTED_INPUT
    assert bundle.estimator.calls == 0
    assert predictor.ready
