"""Real Kafka tests. Every test owns a disposable broker; no development topic is accessed."""
from contextlib import ExitStack
from datetime import datetime, timedelta, timezone
import json
import os
from pathlib import Path
import socket
import subprocess
from time import monotonic, sleep
from types import SimpleNamespace
from uuid import uuid4
import docker
import pytest
from confluent_kafka import Consumer, Producer, TopicPartition, OFFSET_BEGINNING
from confluent_kafka.admin import (AdminClient, NewTopic, ConfigResource, ConfigEntry,
                                  AlterConfigOpType, ResourceType)
from fastapi.testclient import TestClient
from app.kafka.config import REQUEST_TOPIC, ASSESSMENT_TOPIC, KafkaSettings, SanitizedKafkaLogger
from app.kafka.consumer import KafkaWorker
from app.kafka.errors import KafkaFailureCode
from app.kafka.processor import AssessmentProcessor
from securepay_fraud.events import parse_event
from securepay_fraud.main import create_app
from securepay_fraud.model_loader import load_trusted_model
from securepay_fraud.predictor import Predictor

pytestmark = pytest.mark.integration
FIXTURE = Path(__file__).resolve().parents[2] / "backend/src/test/resources/contracts/payment-requested-v2.json"


def until(condition, timeout=20):
    deadline = monotonic() + timeout
    while monotonic() < deadline:
        if condition():
            return
        sleep(0.05)
    raise AssertionError("Expected real Kafka condition was not reached")


@pytest.fixture
def broker():
    # Use the caller's Docker context, but create/delete only this random, labelled container.
    if os.environ.get("DOCKER_HOST"):
        client = docker.from_env()
    else:
        endpoint = subprocess.check_output(
            ["docker", "context", "inspect", "--format", "{{.Endpoints.docker.Host}}"], text=True).strip()
        client = docker.DockerClient(base_url=endpoint)
    container = None
    try:
        client.ping()  # Missing Docker is a test error, not a silently skipped integration test.
        with socket.socket() as reservation:
            reservation.bind(("127.0.0.1", 0))
            port = reservation.getsockname()[1]
        address = f"127.0.0.1:{port}"
        container = client.containers.run(
            "apache/kafka:4.4.0", detach=True, name=f"securepay-792-{uuid4().hex}",
            ports={"9092/tcp": ("127.0.0.1", port)},
            labels={"securepay.test.milestone": "7.9.2"},
            environment={
                "KAFKA_NODE_ID": "1", "KAFKA_PROCESS_ROLES": "broker,controller",
                "KAFKA_CONTROLLER_QUORUM_VOTERS": "1@localhost:9093",
                "KAFKA_CONTROLLER_LISTENER_NAMES": "CONTROLLER",
                "KAFKA_LISTENERS": "INTERNAL://:19092,HOST://:9092,CONTROLLER://:9093",
                "KAFKA_ADVERTISED_LISTENERS": f"INTERNAL://localhost:19092,HOST://{address}",
                "KAFKA_LISTENER_SECURITY_PROTOCOL_MAP": "INTERNAL:PLAINTEXT,HOST:PLAINTEXT,CONTROLLER:PLAINTEXT",
                "KAFKA_INTER_BROKER_LISTENER_NAME": "INTERNAL", "KAFKA_AUTO_CREATE_TOPICS_ENABLE": "false",
                "KAFKA_OFFSETS_TOPIC_REPLICATION_FACTOR": "1", "KAFKA_DEFAULT_REPLICATION_FACTOR": "1",
                "KAFKA_MIN_INSYNC_REPLICAS": "1", "KAFKA_TRANSACTION_STATE_LOG_REPLICATION_FACTOR": "1",
                "KAFKA_TRANSACTION_STATE_LOG_MIN_ISR": "1", "KAFKA_GROUP_INITIAL_REBALANCE_DELAY_MS": "0",
                "KAFKA_HEAP_OPTS": "-Xms256m -Xmx512m"})
        admin = AdminClient({"bootstrap.servers": address}, logger=SanitizedKafkaLogger())
        def connected():
            try:
                return bool(admin.list_topics(timeout=1).brokers)
            except Exception:
                return False
        until(connected, 60)
        futures = admin.create_topics([NewTopic(name, 1, 1, config={"min.insync.replicas": "1",
                                    "max.message.bytes": "131072"}) for name in [REQUEST_TOPIC, ASSESSMENT_TOPIC]])
        for future in futures.values():
            future.result(15)
        yield SimpleNamespace(address=address, admin=admin, container=container)
    finally:
        if container is not None:
            try:
                container.reload()
                if container.attrs["State"].get("Paused"):
                    container.unpause()
            finally:
                container.remove(force=True, v=True)
        client.close()


def settings_for(broker):
    return KafkaSettings(enabled=True, bootstrap_servers=broker.address, group_id=f"test-assessor-{uuid4().hex}",
                         metadata_timeout_seconds=0.5, metadata_interval_seconds=0.25,
                         delivery_timeout_seconds=2, processing_timeout_seconds=10,
                         shutdown_timeout_seconds=10, poll_timeout_seconds=0.05)


def fresh_request(artifact, amount="10.25"):
    request = json.loads(FIXTURE.read_text())
    now = datetime.now(timezone.utc)
    request["occurredAt"] = now.isoformat().replace("+00:00", "Z")
    request["payload"]["assessmentDeadline"] = (now + timedelta(minutes=5)).isoformat().replace("+00:00", "Z")
    request["payload"]["expectedModelDigest"] = artifact.expected_sha256
    request["payload"]["amount"] = amount
    return request


def send(broker, value):
    producer = Producer({"bootstrap.servers": broker.address, "enable.idempotence": True, "acks": "all"},
                        logger=SanitizedKafkaLogger())
    errors = []
    producer.produce(REQUEST_TOPIC, partition=0, key=value["paymentId"].encode(), value=json.dumps(value).encode(),
                     on_delivery=lambda error, message: errors.append(error))
    assert producer.flush(10) == 0
    assert errors == [None]


def observer(broker, group):
    return Consumer({"bootstrap.servers": broker.address, "group.id": group,
                     "enable.auto.commit": False, "enable.auto.offset.store": False}, logger=SanitizedKafkaLogger())


def offset(inspector):
    partitions = inspector.committed([TopicPartition(REQUEST_TOPIC, 0)], timeout=5)
    assert partitions[0].error is None
    return partitions[0].offset


def receive(consumer, count=1):
    results = []
    deadline = monotonic() + 15
    while len(results) < count and monotonic() < deadline:
        message = consumer.poll(0.1)
        if message is not None:
            assert message.error() is None
            results.append(message)
    assert len(results) == count
    return results


def result_observer(broker):
    consumer = observer(broker, f"observer-{uuid4().hex}")
    consumer.assign([TopicPartition(ASSESSMENT_TOPIC, 0, OFFSET_BEGINNING)])
    return consumer


@pytest.mark.parametrize("amount,expected", [("10.25", "LOW_RISK"), ("90.00", "REVIEW_REQUIRED")])
def test_real_request_inference_delivery_and_offset_commit(broker, artifact, amount, expected):
    request = fresh_request(artifact, amount)
    settings = settings_for(broker)
    worker = KafkaWorker(settings, AssessmentProcessor(Predictor(load_trusted_model(artifact)), artifact))
    results, inspector = result_observer(broker), observer(broker, settings.group_id)
    try:
        send(broker, request)
        worker.start()
        message = receive(results)[0]
        assessed = parse_event(message.value(), "assessment")
        assessed.validate_request(parse_event(json.dumps(request).encode(), "request"))
        assert assessed.payload.outcome == expected
        assert message.key().decode() == request["paymentId"]
        until(lambda: offset(inspector) == 1)
        assert worker.ready
    finally:
        assert worker.stop()
        results.close()
        inspector.close()
    assert worker.failure_code is None


def test_redelivery_after_confirmed_delivery_and_failed_commit_keeps_exact_result(broker, artifact):
    settings = settings_for(broker)
    request = fresh_request(artifact)
    class FailCommit:
        def __init__(self, config, **kwargs): self.client = Consumer(config, **kwargs)
        def __getattr__(self, name): return getattr(self.client, name)
        def commit(self, **kwargs): raise RuntimeError("Injected offset acknowledgement failure")
    first = KafkaWorker(settings, AssessmentProcessor(Predictor(load_trusted_model(artifact)), artifact),
                        consumer_factory=FailCommit)
    results, inspector = result_observer(broker), observer(broker, settings.group_id)
    second = None
    try:
        send(broker, request)
        first.start()
        one = receive(results)[0]
        until(lambda: first.failure_code is not None)
        assert first.stop()
        assert first.failure_code == KafkaFailureCode.COMMIT_FAILED
        assert offset(inspector) < 0
        # New model instance and worker, same group; no process-local result cache can help.
        second = KafkaWorker(settings, AssessmentProcessor(Predictor(load_trusted_model(artifact)), artifact))
        second.start()
        two = receive(results)[0]
        assert two.value() == one.value()
        assert two.key() == one.key()
        until(lambda: offset(inspector) == 1)
    finally:
        assert first.stop()
        if second:
            assert second.stop()
        results.close()
        inspector.close()


def test_duplicate_logical_request_at_different_offsets_has_one_assessment_identity(broker, artifact):
    request = fresh_request(artifact)
    settings = settings_for(broker)
    worker = KafkaWorker(settings, AssessmentProcessor(Predictor(load_trusted_model(artifact)), artifact))
    results, inspector = result_observer(broker), observer(broker, settings.group_id)
    try:
        send(broker, request)
        send(broker, request)
        worker.start()
        messages = receive(results, 2)
        assert messages[0].value() == messages[1].value()
        until(lambda: offset(inspector) == 2)
    finally:
        assert worker.stop()
        results.close()
        inspector.close()


def test_invalid_request_blocks_later_offsets_instead_of_skipping(broker, artifact):
    settings = settings_for(broker)
    request = fresh_request(artifact)
    legacy = fresh_request(artifact)
    legacy["schemaVersion"] = 1
    worker = KafkaWorker(settings, AssessmentProcessor(Predictor(load_trusted_model(artifact)), artifact))
    results, inspector = result_observer(broker), observer(broker, settings.group_id)
    try:
        send(broker, request)
        send(broker, legacy)
        send(broker, request)
        worker.start()
        receive(results)
        until(lambda: worker.failure_code is not None)
        assert worker.stop()
        assert worker.failure_code == KafkaFailureCode.INVALID_REQUEST
        assert offset(inspector) == 1  # offset 1 is the unprocessed legacy request
        assert results.poll(0.5) is None
    finally:
        assert worker.stop()
        results.close()
        inspector.close()


def set_result_limit(broker, size):
    resource = ConfigResource(ResourceType.TOPIC, ASSESSMENT_TOPIC, incremental_configs=[
        ConfigEntry("max.message.bytes", str(size), incremental_operation=AlterConfigOpType.SET)])
    for future in broker.admin.incremental_alter_configs([resource]).values():
        future.result(10)


def test_real_broker_rejection_does_not_commit_and_manual_restart_recovers(broker, artifact):
    settings = settings_for(broker)
    request = fresh_request(artifact)
    set_result_limit(broker, 256)  # real broker negative delivery acknowledgement
    first = KafkaWorker(settings, AssessmentProcessor(Predictor(load_trusted_model(artifact)), artifact))
    results, inspector = result_observer(broker), observer(broker, settings.group_id)
    second = None
    try:
        send(broker, request)
        send(broker, request)
        first.start()
        until(lambda: first.failure_code is not None)
        assert first.stop()
        assert first.failure_code == KafkaFailureCode.PUBLICATION_FAILED
        assert offset(inspector) < 0
        assert results.poll(0.5) is None
        set_result_limit(broker, 131072)
        second = KafkaWorker(settings, AssessmentProcessor(Predictor(load_trusted_model(artifact)), artifact))
        second.start()
        receive(results, 2)
        until(lambda: offset(inspector) == 2)
    finally:
        assert first.stop()
        if second:
            assert second.stop()
        results.close()
        inspector.close()


def test_real_lifecycle_readiness_and_broker_outage_fail_closed(broker, artifact):
    settings = settings_for(broker)
    app = create_app(artifact, settings)
    with TestClient(app) as client:
        until(lambda: client.get("/ready").status_code == 200)
        broker.container.pause()
        try:
            until(lambda: app.state.runtime.worker.failure_code is not None)
            assert client.get("/ready").status_code == 503
            assert client.get("/health").status_code == 200
        finally:
            broker.container.unpause()
        # Fail-stop foundation does not silently restart on broker recovery.
        assert client.get("/ready").status_code == 503
    assert not app.state.runtime.ready
