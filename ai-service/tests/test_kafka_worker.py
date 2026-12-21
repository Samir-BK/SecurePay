from collections import deque
from threading import Event
from time import monotonic, sleep
from types import SimpleNamespace
import pytest
from confluent_kafka import TopicPartition, OFFSET_INVALID
from app.kafka.config import REQUEST_TOPIC, ASSESSMENT_TOPIC, KafkaSettings
from app.kafka.consumer import KafkaWorker
from app.kafka.errors import KafkaFailure, KafkaFailureCode
from app.kafka.processor import PreparedAssessment


def until(condition, timeout=3):
    deadline = monotonic() + timeout
    while monotonic() < deadline:
        if condition():
            return
        sleep(0.005)
    raise AssertionError("Expected worker condition was not reached")


def metadata():
    entry = SimpleNamespace(error=None, partitions={0: SimpleNamespace(error=None)})
    return SimpleNamespace(topics={REQUEST_TOPIC: entry, ASSESSMENT_TOPIC: entry})


class Message:
    def __init__(self, offset, partition=0, error=None):
        self.position, self.part, self.err = offset, partition, error
    def topic(self): return REQUEST_TOPIC
    def partition(self): return self.part
    def offset(self): return self.position
    def error(self): return self.err
    def key(self): return b"key"
    def value(self): return str(self.position).encode()


class FakeConsumer:
    def __init__(self, messages, trace, commit_failure=False, lost=False):
        self.messages, self.trace = deque(messages), trace
        self.commit_failure, self.lost = commit_failure, lost
        self.closed = False
        self.commits = []
        self.assigned = False
        self.metadata_failure = False
        self.config = None

    def committed(self, partitions, timeout):
        return [TopicPartition(p.topic,p.partition,OFFSET_INVALID) for p in partitions]

    def get_watermark_offsets(self, partition, timeout, cached):
        return (0,100000)

    def assign(self, partitions):
        self.positions=partitions

    def subscribe(self, topics, **callbacks):
        self.callbacks = callbacks

    def list_topics(self, timeout):
        if self.metadata_failure:
            raise RuntimeError("private-test-sentinel")
        return metadata()

    def poll(self, timeout):
        if not self.assigned:
            self.callbacks["on_assign"](self, [TopicPartition(REQUEST_TOPIC, 0), TopicPartition(REQUEST_TOPIC, 1)])
            self.assigned = True
            if self.lost:
                self.callbacks["on_lost"](self, [])
        if self.messages:
            return self.messages.popleft()
        sleep(0.005)
        return None

    def commit(self, *, offsets, asynchronous):
        assert asynchronous is False
        assert len(offsets) == 1
        self.trace.append(("commit", offsets[0].partition, offsets[0].offset))
        if self.commit_failure:
            raise RuntimeError("private-test-sentinel")
        self.commits.extend(offsets)
        return offsets

    def close(self):
        self.closed = True
        self.trace.append(("consumer_close",))


class FakePublisher:
    def __init__(self, trace, failure=False, block=False):
        self.trace, self.failure, self.block = trace, failure, block
        self.entered = Event()
        self.closed = False

    def check_connection(self): pass
    def publish(self, assessment, stop, deadline):
        self.trace.append(("publish", assessment.value))
        self.entered.set()
        if self.block:
            stop.wait(3)
        if self.failure:
            raise KafkaFailure(KafkaFailureCode.PUBLICATION_FAILED)
        self.trace.append(("confirmed",))
    def close(self): self.closed = True


class FakeProcessor:
    def __init__(self, trace, fail_at=None):
        self.ready = True
        self.trace, self.fail_at = trace, fail_at
        self.values = []
    def check_connection(self, stop, deadline): pass
    def drain_one(self, producer, stop, deadline): pass
    def handle(self, topic, partition, offset, key, value, producer, stop, deadline):
        assessment = self.process(topic,key,value)
        if stop.is_set(): return
        import app.kafka.consumer as consumer_module
        if consumer_module.monotonic() >= deadline:
            raise KafkaFailure(KafkaFailureCode.PROCESSING_TIMEOUT)
        producer.publish(assessment,stop,deadline)
    def process(self, topic, key, value):
        self.values.append(value)
        if value == self.fail_at:
            raise KafkaFailure(KafkaFailureCode.INVALID_REQUEST)
        self.trace.append(("processed", value))
        return PreparedAssessment("key", value)


def worker_factory(messages, *, invalid=None, publication_failure=False, commit_failure=False, lost=False, block=False):
    trace = []
    consumer = FakeConsumer(messages, trace, commit_failure, lost)
    publisher = FakePublisher(trace, publication_failure, block)
    processor = FakeProcessor(trace, invalid)
    settings = KafkaSettings(enabled=True, bootstrap_servers="localhost:12345", metadata_interval_seconds=0.1,
                             metadata_timeout_seconds=0.1, delivery_timeout_seconds=1,
                             processing_timeout_seconds=5, shutdown_timeout_seconds=5, poll_timeout_seconds=0.05,
                             retry_base_seconds=0.01,retry_max_seconds=0.02)
    def client(config, **kwargs):
        consumer.config = config
        return consumer
    worker = KafkaWorker(settings, processor, client, lambda _: publisher)
    return worker, consumer, publisher, processor, trace


def test_exact_offset_commit_follows_delivery_not_prefetch_position():
    worker, consumer, publisher, processor, trace = worker_factory([Message(41)])
    worker.start()
    try:
        until(lambda: bool(consumer.commits))
        assert trace[:4] == [("processed", b"41"), ("publish", b"41"), ("confirmed",), ("commit", 0, 42)]
        assert consumer.config["enable.auto.commit"] is False
        assert consumer.config["enable.auto.offset.store"] is False
        assert worker.ready
    finally:
        assert worker.stop()
    assert consumer.closed and publisher.closed
    assert not worker.ready


def test_failure_cannot_skip_earlier_request_or_commit_other_partition_positions():
    worker, consumer, publisher, processor, trace = worker_factory([Message(0), Message(7, 1), Message(1)], invalid=b"7")
    worker.start()
    until(lambda: consumer.closed)
    assert worker.stop()
    assert [(p.partition, p.offset) for p in consumer.commits] == [(0, 1)]
    assert processor.values == [b"0", b"7"]
    assert worker.failure_code == KafkaFailureCode.INVALID_REQUEST
    assert not worker.ready


@pytest.mark.parametrize("variant", ["PUBLISH", "COMMIT", "LOST_ASSIGNMENT", "CONSUMER_ERROR"])
def test_transport_and_ownership_failures_stop_without_processing_later_records(variant, caplog):
    message = Message(0, error="private-test-sentinel" if variant == "CONSUMER_ERROR" else None)
    worker, consumer, publisher, processor, trace = worker_factory([message, Message(1)],
        publication_failure=variant == "PUBLISH", commit_failure=variant == "COMMIT", lost=variant == "LOST_ASSIGNMENT")
    worker.start()
    until(lambda: consumer.closed)
    assert worker.stop()
    assert consumer.commits == []
    assert b"1" not in processor.values
    assert not worker.ready
    assert "private-test-sentinel" not in caplog.text


def test_graceful_stop_never_commits_interrupted_publication():
    worker, consumer, publisher, processor, trace = worker_factory([Message(0), Message(1)], block=True)
    worker.start()
    assert publisher.entered.wait(2)
    assert worker.stop()
    assert consumer.commits == []
    assert processor.values == [b"0"]
    assert consumer.closed and publisher.closed


def test_idle_connection_failure_changes_readiness_and_closes_clients():
    worker, consumer, publisher, processor, trace = worker_factory([])
    worker.start()
    until(lambda: worker.ready)
    consumer.metadata_failure = True
    until(lambda: consumer.closed)
    assert worker.stop()
    assert worker.failure_code == KafkaFailureCode.CONNECTION_FAILED
    assert not worker.ready
    assert publisher.closed


def test_processing_budget_exhaustion_cannot_publish_or_commit(monkeypatch):
    import app.kafka.consumer as consumer_module
    worker, consumer, publisher, processor, trace = worker_factory([Message(0), Message(1)])
    clock = [0.0]
    monkeypatch.setattr(consumer_module, "monotonic", lambda: clock[0])
    original = processor.process
    def slow(*args):
        result = original(*args)
        clock[0] = 100.0
        return result
    monkeypatch.setattr(processor, "process", slow)
    worker.start()
    until(lambda: consumer.closed)
    assert worker.stop()
    assert worker.failure_code == KafkaFailureCode.PROCESSING_TIMEOUT
    assert not publisher.entered.is_set()
    assert consumer.commits == []
    assert processor.values == [b"0"]


@pytest.mark.parametrize("variant", ["ERROR", "WRONG_OFFSET"])
def test_unconfirmed_commit_response_halts_before_next_record(variant, monkeypatch):
    worker, consumer, publisher, processor, trace = worker_factory([Message(0), Message(1)])
    def unconfirmed(**kwargs):
        return [SimpleNamespace(topic=REQUEST_TOPIC, partition=0,
            offset=2 if variant == "WRONG_OFFSET" else 1,
            error=RuntimeError("private-test-sentinel") if variant == "ERROR" else None)]
    monkeypatch.setattr(consumer, "commit", unconfirmed)
    worker.start()
    until(lambda: consumer.closed)
    assert worker.stop()
    assert worker.failure_code == KafkaFailureCode.COMMIT_FAILED
    assert processor.values == [b"0"]
    assert consumer.commits == []


def test_shutdown_timeout_stays_unready_and_late_work_cannot_commit(monkeypatch):
    worker, consumer, publisher, processor, trace = worker_factory([Message(0)])
    entered, release = Event(), Event()
    original_process = processor.process
    def blocked(*args):
        entered.set()
        assert release.wait(3)
        return original_process(*args)
    monkeypatch.setattr(processor, "process", blocked)
    worker.start()
    assert entered.wait(2)
    original_join = worker._thread.join
    monkeypatch.setattr(worker._thread, "join", lambda timeout: None)
    try:
        assert not worker.stop()
        assert worker.failure_code == KafkaFailureCode.SHUTDOWN_TIMEOUT
        assert not worker.ready
    finally:
        monkeypatch.setattr(worker._thread, "join", original_join)
        release.set()
        assert worker.stop()
    assert consumer.closed
    assert consumer.commits == []
    assert not publisher.entered.is_set()


def test_failed_thread_start_can_be_stopped_without_joining_unstarted_thread(monkeypatch):
    worker, consumer, publisher, processor, trace = worker_factory([])
    def failure():
        raise RuntimeError("Thread start failed")
    monkeypatch.setattr(worker._thread, "start", failure)
    with pytest.raises(RuntimeError):
        worker.start()
    assert worker.stop()
    assert not worker.ready
    with pytest.raises(RuntimeError):
        worker.start()


def test_stop_before_start_never_creates_clients():
    worker, consumer, publisher, processor, trace = worker_factory([])
    assert worker.stop()
    with pytest.raises(RuntimeError):
        worker.start()
    assert consumer.config is None


@pytest.mark.parametrize("cursor", [1,101])
def test_out_of_range_committed_cursor_cannot_jump_or_process(cursor,monkeypatch):
    worker,consumer,publisher,processor,trace=worker_factory([Message(50)])
    monkeypatch.setattr(consumer,"committed",lambda partitions,timeout:[TopicPartition(p.topic,p.partition,cursor) for p in partitions])
    monkeypatch.setattr(consumer,"get_watermark_offsets",lambda *args,**kwargs:(10,100))
    worker.start()
    until(lambda:consumer.closed)
    assert worker.stop()
    assert consumer.commits==[] and processor.values==[]
    assert worker.failure_code==KafkaFailureCode.CONSUMPTION_FAILED


def test_new_group_starts_explicitly_at_retained_low_watermark(monkeypatch):
    worker,consumer,publisher,processor,trace=worker_factory([])
    monkeypatch.setattr(consumer,"get_watermark_offsets",lambda *args,**kwargs:(10,100))
    worker.start()
    try:
        until(lambda:worker.ready)
        assert all(position.offset==10 for position in consumer.positions)
    finally:assert worker.stop()
