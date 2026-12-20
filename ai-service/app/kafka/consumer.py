"""Single-threaded fail-stop worker: poll -> process -> confirmed delivery -> exact sync commit."""
import logging
from threading import Event, Lock, Thread
from time import monotonic
from confluent_kafka import Consumer, TopicPartition
from .config import REQUEST_TOPIC, KafkaSettings, SanitizedKafkaLogger, require_topic
from .errors import KafkaFailure, KafkaFailureCode
from .producer import AssessmentProducer

logger = logging.getLogger(__name__)


class KafkaWorker:
    def __init__(self, settings: KafkaSettings, processor, consumer_factory=Consumer,
                 producer_factory=AssessmentProducer):
        if not settings.enabled:
            raise ValueError("Kafka worker requires explicit enablement")
        self.settings, self.processor = settings, processor
        self.consumer_factory, self.producer_factory = consumer_factory, producer_factory
        self._stop = Event()
        self._lock = Lock()
        self._connected = False
        self._owned = set()
        self._last_check = 0
        self._failure = None
        self._started = False
        self._thread = Thread(target=self._run, name="securepay-fraud-kafka", daemon=True)

    @property
    def failure_code(self):
        with self._lock:
            return self._failure

    @property
    def ready(self):
        with self._lock:
            freshness = self.settings.metadata_interval_seconds + 2 * self.settings.metadata_timeout_seconds + 1
            return (self._thread.is_alive() and not self._stop.is_set() and self._failure is None
                    and self._connected and bool(self._owned) and monotonic() - self._last_check <= freshness)

    def start(self):
        if self._started or self._stop.is_set():
            raise RuntimeError("A worker cannot be restarted; create a new application lifecycle")
        self._thread.start()
        self._started = True

    def stop(self):
        self._stop.set()
        if self._started:
            self._thread.join(self.settings.shutdown_timeout_seconds)
            if self._thread.is_alive():
                self._fail(KafkaFailureCode.SHUTDOWN_TIMEOUT)
                return False
        return True

    def _fail(self, code):
        with self._lock:
            if self._failure is None:
                self._failure = code
            self._connected = False
        logger.error("Kafka worker halted code=%s", code.value)

    def _assigned(self, consumer, partitions):
        with self._lock:
            self._owned = {(p.topic, p.partition) for p in partitions}

    def _revoked(self, consumer, partitions):
        # Never commit on rebalance/loss; broker group-generation fencing also applies to sync commits.
        with self._lock:
            self._owned.clear()

    def _run(self):
        consumer = producer = None
        try:
            consumer = self.consumer_factory(self.settings.consumer_config(), logger=SanitizedKafkaLogger())
            producer = self.producer_factory(self.settings)
            consumer.subscribe([REQUEST_TOPIC], on_assign=self._assigned, on_revoke=self._revoked, on_lost=self._revoked)
            next_check = 0
            while not self._stop.is_set():
                if monotonic() >= next_check:
                    try:
                        require_topic(consumer.list_topics(timeout=self.settings.metadata_timeout_seconds), REQUEST_TOPIC)
                        producer.check_connection()
                    except Exception:
                        raise KafkaFailure(KafkaFailureCode.CONNECTION_FAILED) from None
                    with self._lock:
                        self._connected = True
                        self._last_check = monotonic()
                    next_check = monotonic() + self.settings.metadata_interval_seconds
                message = consumer.poll(self.settings.poll_timeout_seconds)
                if message is None:
                    continue
                if message.error() is not None:
                    raise KafkaFailure(KafkaFailureCode.CONSUMPTION_FAILED)
                with self._lock:
                    owned = (message.topic(), message.partition()) in self._owned
                if not owned:
                    raise KafkaFailure(KafkaFailureCode.CONSUMPTION_FAILED)
                if self._stop.is_set():
                    break
                deadline = monotonic() + self.settings.processing_timeout_seconds
                assessment = self.processor.process(message.topic(), message.key(), message.value())
                if self._stop.is_set():
                    break
                if monotonic() >= deadline:
                    raise KafkaFailure(KafkaFailureCode.PROCESSING_TIMEOUT)
                producer.publish(assessment, self._stop, deadline)
                if self._stop.is_set():
                    break
                if monotonic() >= deadline:
                    raise KafkaFailure(KafkaFailureCode.PROCESSING_TIMEOUT)
                # Commit only this record's next offset, never the consumer's fetched/stored positions.
                expected = TopicPartition(message.topic(), message.partition(), message.offset() + 1)
                try:
                    result = consumer.commit(offsets=[expected], asynchronous=False)
                    if (len(result) != 1 or result[0].error is not None or result[0].topic != expected.topic
                        or result[0].partition != expected.partition or result[0].offset != expected.offset):
                        raise ValueError("Offset commit not confirmed")
                except Exception:
                    raise KafkaFailure(KafkaFailureCode.COMMIT_FAILED) from None
        except KafkaFailure as failure:
            if not (failure.code == KafkaFailureCode.STOPPED and self._stop.is_set()):
                self._fail(failure.code)
        except Exception:
            self._fail(KafkaFailureCode.UNEXPECTED_FAILURE)
        finally:
            with self._lock:
                self._connected = False
                self._owned.clear()
            if consumer is not None:
                try:
                    consumer.close()  # auto commit/store are both disabled
                except Exception:
                    self._fail(KafkaFailureCode.SHUTDOWN_FAILED)
            if producer is not None:
                try:
                    producer.close()
                except Exception:
                    self._fail(KafkaFailureCode.SHUTDOWN_FAILED)
