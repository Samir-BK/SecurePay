from threading import Event
from time import monotonic
import logging
import pytest
from pydantic import ValidationError
from app.kafka.config import ASSESSMENT_TOPIC, KafkaSettings, SanitizedKafkaLogger
from app.kafka.errors import KafkaFailure, KafkaFailureCode
from app.kafka.producer import AssessmentProducer
from test_kafka_processor import process, processor_factory, kafka_request


def test_client_defaults_preserve_delivery_and_offset_guarantees():
    settings = KafkaSettings(enabled=True, bootstrap_servers="localhost:12345")
    consumer, producer = settings.consumer_config(), settings.producer_config()
    assert consumer["enable.auto.commit"] is False
    assert consumer["enable.auto.offset.store"] is False
    assert consumer["auto.offset.reset"] == "error"
    assert consumer["isolation.level"] == "read_committed"
    assert consumer["group.id"] != "securepay-fraud-results-v1"
    assert producer["enable.idempotence"] is True
    assert producer["acks"] == "all"
    assert producer["max.in.flight.requests.per.connection"] == 1
    assert producer["allow.auto.create.topics"] is False


@pytest.mark.parametrize("changes", [{"enabled": True}, {"enabled": "yes"}, {"enabled": 1},
    {"enabled": True, "bootstrap_servers": " "}, {"metadata_timeout_seconds": float("nan")},
    {"delivery_timeout_seconds": 30}, {"shutdown_timeout_seconds": 3},
    {"sasl_password": "private-test-sentinel"}, {"security_protocol": "SASL_SSL"}])
def test_invalid_or_unsafe_configuration_rejected(changes):
    with pytest.raises(ValidationError) as failure:
        KafkaSettings(**changes)
    assert "private-test-sentinel" not in str(failure.value)


def test_explicit_environment_and_secret_redaction(monkeypatch, caplog):
    monkeypatch.setenv("FRAUD_KAFKA_ENABLED", "true")
    monkeypatch.setenv("FRAUD_KAFKA_BOOTSTRAP_SERVERS", "localhost:12345")
    monkeypatch.setenv("FRAUD_KAFKA_SECURITY_PROTOCOL", "SASL_SSL")
    monkeypatch.setenv("FRAUD_KAFKA_SASL_USERNAME", "private-user")
    monkeypatch.setenv("FRAUD_KAFKA_SASL_PASSWORD", "private-test-sentinel")
    settings = KafkaSettings.from_environment()
    assert settings.enabled
    assert settings.common_config()["sasl.password"] == "private-test-sentinel"
    assert "private-test-sentinel" not in repr(settings)
    SanitizedKafkaLogger().log(logging.ERROR, "private-user private-test-sentinel", exc_info=True)
    assert "private-test-sentinel" not in caplog.text
    assert "private-user" not in caplog.text


class FakeProducerClient:
    def __init__(self, mode="success"):
        self.mode = mode
        self.sent = []
        self.callback = None
        self.polls = 0
        self.flush_result = 0

    def produce(self, topic, *, key, value, on_delivery):
        if self.mode == "enqueue_error":
            raise BufferError("private-test-sentinel")
        self.sent.append((topic, key, value))
        self.callback = on_delivery

    def poll(self, timeout):
        self.polls += 1
        if self.callback and self.mode != "unconfirmed":
            callback, self.callback = self.callback, None
            callback(None if self.mode == "success" else RuntimeError("private-test-sentinel"), None)

    def flush(self, timeout):
        return self.flush_result


@pytest.mark.parametrize("mode,code", [("enqueue_error", KafkaFailureCode.PUBLICATION_FAILED),
    ("delivery_error", KafkaFailureCode.PUBLICATION_FAILED), ("unconfirmed", KafkaFailureCode.DELIVERY_UNCONFIRMED)])
def test_enqueue_and_delivery_failures_never_look_confirmed(processor_factory, kafka_request, mode, code):
    processor, _ = processor_factory()
    client = FakeProducerClient(mode)
    producer = AssessmentProducer(KafkaSettings(), lambda config, **kwargs: client)
    with pytest.raises(KafkaFailure) as error:
        producer.publish(process(processor, kafka_request), Event(), monotonic() + 0.02)
    assert error.value.code == code
    assert "private-test-sentinel" not in str(error.value)


def test_publication_requires_successful_delivery_callback(processor_factory, kafka_request):
    processor, _ = processor_factory()
    prepared = process(processor, kafka_request)
    client = FakeProducerClient()
    producer = AssessmentProducer(KafkaSettings(), lambda config, **kwargs: client)
    producer.publish(prepared, Event(), monotonic() + 1)
    assert client.polls >= 1
    assert client.sent == [(ASSESSMENT_TOPIC, prepared.key.encode(), prepared.value)]
    producer.close()


def test_shutdown_does_not_enqueue_new_publication(processor_factory, kafka_request):
    processor, _ = processor_factory()
    client = FakeProducerClient()
    producer = AssessmentProducer(KafkaSettings(), lambda config, **kwargs: client)
    stop = Event()
    stop.set()
    with pytest.raises(KafkaFailure):
        producer.publish(process(processor, kafka_request), stop, monotonic() + 1)
    assert client.sent == []
    client.flush_result = 1
    with pytest.raises(KafkaFailure):
        producer.close()


@pytest.mark.parametrize('code,transient',[('MSG_SIZE_TOO_LARGE',False),('_MSG_TIMED_OUT',True)])
def test_native_delivery_errors_distinguish_permanent_and_transient_failures(processor_factory,kafka_request,code,transient):
    from confluent_kafka import KafkaError
    processor,_=processor_factory()
    client=FakeProducerClient()
    def failure(timeout):
        if client.callback:
            callback,client.callback=client.callback,None
            callback(KafkaError(getattr(KafkaError,code),'private-test-sentinel'),None)
    client.poll=failure
    producer=AssessmentProducer(KafkaSettings(),lambda config,**kwargs:client)
    with pytest.raises(KafkaFailure) as failed:
        producer.publish(process(processor,kafka_request),Event(),monotonic()+1)
    assert failed.value.transient is transient
    assert 'private-test-sentinel' not in str(failed.value)
