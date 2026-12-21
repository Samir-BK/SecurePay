"""The same JSON fixtures are accepted by Java and Python validators."""
from decimal import Decimal
import json
from pathlib import Path

import pytest
from pydantic import ValidationError
from securepay_fraud.events import (FraudAssessedV2, PaymentRequestedV2, UnsupportedEventVersion,
                                    parse_event, wire_probability)

FIXTURES = Path(__file__).resolve().parents[2] / "backend/src/test/resources/contracts"


def fixture(kind):
    name = "payment-requested" if kind == "request" else "fraud-assessed"
    return json.loads((FIXTURES / f"{name}-v2.json").read_text())


def parse(value, kind):
    return parse_event(json.dumps(value).encode(), kind)


def test_shared_contracts_preserve_exact_money_and_request_binding():
    request = parse(fixture("request"), "request")
    result = parse(fixture("assessment"), "assessment")
    assert isinstance(request, PaymentRequestedV2)
    assert isinstance(result, FraudAssessedV2)
    assert result.validate_request(request) is result
    assert request.payload.features().amount == Decimal("10.25")
    assert request.payload.features().sender_balance == Decimal("100.00")
    assert request.payload.features().recipient_balance == Decimal("20.00")
    assert request.model_dump(mode="json") == fixture("request")
    assert result.model_dump(mode="json") == fixture("assessment")


@pytest.mark.parametrize("kind", ["request", "assessment"])
@pytest.mark.parametrize("version", [1, 0, 3, True, 2.0, None, "2"])
def test_legacy_and_unknown_versions_rejected_explicitly(kind, version):
    value = fixture(kind)
    value["schemaVersion"] = version
    with pytest.raises(UnsupportedEventVersion):
        parse(value, kind)


@pytest.mark.parametrize("field", ["senderBalance", "recipientBalance"])
@pytest.mark.parametrize("value", [None, 0, 1.25, "NaN", "-0.01", "100.001", "100000000000000000.00", "01.00"])
def test_money_snapshot_wire_contract(field, value):
    request = fixture("request")
    request["payload"][field] = value
    with pytest.raises(ValidationError):
        parse(request, "request")


@pytest.mark.parametrize("field", ["senderBalance", "recipientBalance", "threshold"])
def test_missing_snapshots_or_threshold_never_default(field):
    request = fixture("request")
    del request["payload"][field]
    with pytest.raises(ValidationError):
        parse(request, "request")


def test_maximum_balances_remain_exact_and_zero_recipient_is_supported():
    request = fixture("request")
    request["payload"].update(senderBalance="99999999999999999.99", recipientBalance="0.00")
    features = parse(request, "request").payload.features()
    assert features.sender_balance == Decimal("99999999999999999.99")
    assert features.recipient_balance == 0


@pytest.mark.parametrize("score", ["0.250000", "0.900000", None, 0.1, "0.1000001", "NaN"])
def test_invalid_or_boundary_low_risk_results_rejected(score):
    result = fixture("assessment")
    result["payload"]["riskScore"] = score
    with pytest.raises(ValidationError):
        parse(result, "assessment")


@pytest.mark.parametrize("outcome", ["REVIEW_REQUIRED", "ERROR"])
def test_review_and_error_never_need_low_risk_probability(outcome):
    result = fixture("assessment")
    result["payload"]["outcome"] = outcome
    if outcome == "ERROR":
        result["payload"].update(riskScore=None, modelVersion=None, modelDigest=None,
                                  errorCode="FEATURE_UNAVAILABLE")
    else:
        result["payload"]["riskScore"] = "0.250000"
    assert parse(result, "assessment").payload.outcome == outcome


def test_insufficient_snapshot_is_valid_request_but_not_supported_model_input():
    request = fixture("request")
    request["payload"]["senderBalance"] = "0.00"
    parsed = parse(request, "request")
    assert not parsed.payload.model_eligible
    with pytest.raises(ValueError):
        parsed.payload.features()
    with pytest.raises(ValueError):
        parse(fixture("assessment"), "assessment").validate_request(parsed)
    reviewed = fixture("assessment")
    reviewed["payload"]["outcome"] = "REVIEW_REQUIRED"
    parse(reviewed, "assessment").validate_request(parsed)


@pytest.mark.parametrize("field", ["assessmentId", "assessmentGeneration", "requestFingerprint", "acceptedPaymentVersion",
                                    "policyVersion", "modelVersion", "modelDigest", "threshold"])
def test_assessment_correlation_mismatch_fails_closed(field):
    request = parse(fixture("request"), "request")
    result = fixture("assessment")
    replacements = {"assessmentId": "77777777-7777-4777-8777-777777777777", "assessmentGeneration": 2,
                    "requestFingerprint": "cd" * 32, "acceptedPaymentVersion": 1,
                    "policyVersion": "different-policy", "modelVersion": "2.0.0",
                    "modelDigest": "ab" * 32, "threshold": "0.500000"}
    result["payload"][field] = replacements[field]
    if field == "assessmentId":
        result["aggregateId"] = replacements[field]
    with pytest.raises(ValueError):
        parse(result, "assessment").validate_request(request)


@pytest.mark.parametrize("kind", ["request", "assessment"])
@pytest.mark.parametrize("variant", ["DUPLICATE", "TRAILING", "UTF8", "OVERSIZE", "NONFINITE", "UNKNOWN_FIELD", "BAD_CORRELATION", "BAD_UUID", "BAD_TIME"])
def test_strict_envelope_and_raw_json(kind, variant):
    value = fixture(kind)
    if variant == "UNKNOWN_FIELD":
        value["credential"] = "private-test-sentinel"
    elif variant == "BAD_CORRELATION":
        value["correlationId"] = "77777777-7777-4777-8777-777777777777"
    elif variant == "BAD_UUID":
        value["eventId"] = "1-1-1-1-1"
    elif variant == "BAD_TIME":
        value["occurredAt"] = "2026-12-20T12:00:00"
    data = json.dumps(value).encode()
    if variant == "DUPLICATE":
        data = b'{"schemaVersion":2,' + data[1:]
    elif variant == "TRAILING":
        data += b' {}'
    elif variant == "UTF8":
        data = b'\xc3\x28'
    elif variant == "OVERSIZE":
        data = b' ' * 65537
    elif variant == "NONFINITE":
        data = b'{"schemaVersion": NaN}'
    with pytest.raises(ValueError):
        parse_event(data, kind)


@pytest.mark.parametrize("value,expected", [(0.1, "0.100000"), (0.2499999999, "0.250000"),
                                            (0.25, "0.250000"), (1, "1.000000")])
def test_probability_wire_rounding_is_conservative(value, expected):
    assert wire_probability(value) == expected


@pytest.mark.parametrize("value", [float("nan"), float("inf"), -0.1, 1.1, True])
def test_invalid_wire_probability_fails_closed(value):
    with pytest.raises(ValueError):
        wire_probability(value)


@pytest.mark.parametrize("field", ["aggregateVersion", "sequence"])
@pytest.mark.parametrize("value", [True, 1.0, "1"])
def test_assessment_integer_envelope_fields_reject_coercion(field, value):
    result = fixture("assessment")
    result[field] = value
    with pytest.raises(ValidationError):
        parse(result, "assessment")


@pytest.mark.parametrize("contract,kind", [(PaymentRequestedV2, "request"), (FraudAssessedV2, "assessment")])
def test_pydantic_contracts_also_reject_coercive_schema_versions(contract, kind):
    value = fixture(kind)
    value["schemaVersion"] = 2.0
    with pytest.raises(ValidationError):
        contract.model_validate(value)
