from datetime import datetime, timedelta, timezone
from decimal import Decimal
import json
from pathlib import Path
from uuid import UUID
import pytest
from app.kafka.config import REQUEST_TOPIC
from app.kafka.errors import KafkaFailure, KafkaFailureCode
from app.kafka.processor import AssessmentProcessor
from securepay_fraud.events import parse_event
from securepay_fraud.predictor import Predictor

FIXTURE = Path(__file__).resolve().parents[2] / "backend/src/test/resources/contracts/payment-requested-v2.json"
NOW = datetime(2026, 12, 20, 12, 1, tzinfo=timezone.utc)


@pytest.fixture
def kafka_request():
    value = json.loads(FIXTURE.read_text())
    value["payload"]["expectedModelDigest"] = "a" * 64
    return value


@pytest.fixture
def processor_factory(artifact, bundle_factory):
    def create(score=0.1, clock=None):
        bundle = bundle_factory([[1 - score, score]])
        settings = artifact.model_copy(update={"expected_sha256": "a" * 64})
        return AssessmentProcessor(Predictor(bundle), settings, clock or (lambda: NOW)), bundle
    return create


def process(processor, value):
    return processor.process(REQUEST_TOPIC, value["paymentId"].encode(), json.dumps(value).encode())


@pytest.mark.parametrize("score,outcome,wire", [(0.1, "LOW_RISK", "0.100000"),
    (0.25, "REVIEW_REQUIRED", "0.250000"), (0.249999999, "REVIEW_REQUIRED", "0.250000"),
    (1, "REVIEW_REQUIRED", "1.000000")])
def test_compatible_result_probability_and_complete_correlation(processor_factory, kafka_request, score, outcome, wire):
    processor, _ = processor_factory(score)
    produced = process(processor, kafka_request)
    event = parse_event(produced.value, "assessment")
    request = parse_event(json.dumps(kafka_request).encode(), "request")
    event.validate_request(request)
    assert produced.key == kafka_request["paymentId"]
    assert event.payload.outcome == outcome
    assert event.payload.riskScore == wire
    assert event.payload.threshold == "0.250000"
    assert event.payload.assessmentId == request.payload.assessmentId
    assert event.causationId == request.eventId
    assert event.eventId.version == 5
    assert event.occurredAt == request.occurredAt
    assert "amount" not in event.payload.model_dump()


def test_redelivery_and_restart_keep_exact_identity_and_bytes(processor_factory, kafka_request):
    first, _ = processor_factory()
    second, _ = processor_factory(clock=lambda: NOW + timedelta(seconds=1))
    one = process(first, kafka_request)
    assert process(first, kafka_request) == one
    assert process(second, kafka_request) == one
    kafka_request["payload"]["assessmentId"] = "77777777-7777-4777-8777-777777777777"
    assert process(second, kafka_request).value != one.value


@pytest.mark.parametrize("variant", ["LEGACY", "MISSING_BALANCE", "NUMERIC_MONEY", "NAN", "EXTRA", "BAD_PAYMENT", "ZERO_AMOUNT"])
def test_unsafe_requests_do_not_call_model(processor_factory, kafka_request, variant):
    processor, bundle = processor_factory()
    if variant == "LEGACY":
        kafka_request["schemaVersion"] = 1
    elif variant == "MISSING_BALANCE":
        del kafka_request["payload"]["senderBalance"]
    elif variant == "NUMERIC_MONEY":
        kafka_request["payload"]["amount"] = 1.23
    elif variant == "NAN":
        kafka_request["payload"]["senderBalance"] = "NaN"
    elif variant == "EXTRA":
        kafka_request["private"] = "private-test-sentinel"
    elif variant == "BAD_PAYMENT":
        kafka_request["correlationId"] = "77777777-7777-4777-8777-777777777777"
    else:
        kafka_request["payload"]["amount"] = "0.00"
    with pytest.raises(KafkaFailure) as error:
        process(processor, kafka_request)
    assert error.value.code == KafkaFailureCode.INVALID_REQUEST
    assert bundle.estimator.calls == 0
    assert "private-test-sentinel" not in str(error.value)


@pytest.mark.parametrize("topic,key,value", [("wrong", b"x", b"{}"), (REQUEST_TOPIC, None, b"{}"),
    (REQUEST_TOPIC, b"\xff", b"{}"), (REQUEST_TOPIC, b"x", None)])
def test_routing_tombstones_and_bad_keys_fail_closed(processor_factory, topic, key, value):
    processor, bundle = processor_factory()
    with pytest.raises(KafkaFailure):
        processor.process(topic, key, value)
    assert bundle.estimator.calls == 0


@pytest.mark.parametrize("field,value", [("expectedModelDigest", "b" * 64), ("expectedModelVersion", "2.0.0"),
                                          ("threshold", "0.500000")])
def test_requested_model_policy_must_match_loaded_configuration(processor_factory, kafka_request, field, value):
    processor, bundle = processor_factory()
    kafka_request["payload"][field] = value
    with pytest.raises(KafkaFailure) as failure:
        process(processor, kafka_request)
    assert failure.value.code == KafkaFailureCode.MODEL_MISMATCH
    assert bundle.estimator.calls == 0


def test_unsupported_snapshot_cannot_generate_an_assessment(processor_factory, kafka_request):
    processor, bundle = processor_factory()
    kafka_request["payload"]["senderBalance"] = "0.00"
    with pytest.raises(KafkaFailure) as failure:
        process(processor, kafka_request)
    assert failure.value.code == KafkaFailureCode.UNSUPPORTED_INPUT
    assert bundle.estimator.calls == 0


@pytest.mark.parametrize("expired_after_inference", [False, True])
def test_deadline_is_checked_before_and_after_inference(processor_factory, kafka_request, expired_after_inference):
    expired = NOW + timedelta(minutes=10)
    times = iter([NOW, expired] if expired_after_inference else [expired])
    processor, bundle = processor_factory(clock=lambda: next(times))
    with pytest.raises(KafkaFailure) as failure:
        process(processor, kafka_request)
    assert failure.value.code == KafkaFailureCode.EXPIRED_REQUEST
    assert bundle.estimator.calls == (1 if expired_after_inference else 0)


def test_inference_failure_never_emits_a_transient_result(processor_factory, kafka_request):
    processor, bundle = processor_factory()
    bundle.estimator.probabilities = RuntimeError("private-test-sentinel")
    with pytest.raises(KafkaFailure) as failure:
        process(processor, kafka_request)
    assert failure.value.code == KafkaFailureCode.INFERENCE_FAILED
    assert "private-test-sentinel" not in str(failure.value)
    assert not processor.predictor.ready


def test_valid_body_with_wrong_kafka_payment_key_never_reaches_inference(processor_factory, kafka_request):
    processor, bundle = processor_factory()
    with pytest.raises(KafkaFailure) as failure:
        processor.process(REQUEST_TOPIC, b"77777777-7777-4777-8777-777777777777", json.dumps(kafka_request).encode())
    assert failure.value.code == KafkaFailureCode.INVALID_REQUEST
    assert bundle.estimator.calls == 0
