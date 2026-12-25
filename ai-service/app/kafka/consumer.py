"""Single-threaded fail-stop worker: poll -> process -> confirmed delivery -> exact sync commit."""
import logging
from threading import Event, Lock, Thread
from time import monotonic
from confluent_kafka import Consumer, TopicPartition, OFFSET_INVALID
from .config import REQUEST_TOPIC, KafkaSettings, SanitizedKafkaLogger, require_topic
from .errors import KafkaFailure, KafkaFailureCode
from .producer import AssessmentProducer
from .retry import RetryPolicy
from app.risk_logging import event
from app.observability import record_span

logger = logging.getLogger(__name__)


class KafkaWorker:
    def __init__(self, settings: KafkaSettings, processor, consumer_factory=Consumer,
                 producer_factory=AssessmentProducer):
        if not settings.enabled:
            raise ValueError("Kafka worker requires explicit enablement")
        if not callable(getattr(processor, 'handle', None)):
            raise ValueError("A durable recovery coordinator is required")
        self.settings, self.recovery = settings, processor
        self.retry = RetryPolicy(settings.retry_base_seconds, settings.retry_max_seconds)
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
                    and self._connected and self.recovery.ready and bool(self._owned) and monotonic() - self._last_check <= freshness)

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
        event(logging.ERROR,code.value,phase="worker")

    def _assigned(self, consumer, partitions):
        # Only a genuinely unset group cursor starts at the earliest retained record.
        # Existing out-of-range cursors require intervention; never silently skip retention gaps.
        try:
            committed = consumer.committed(partitions,timeout=max(5,self.settings.metadata_timeout_seconds))
            if len(committed)!=len(partitions):
                raise ValueError()
            for position in committed:
                if position.error is not None:
                    raise ValueError()
                low,high=consumer.get_watermark_offsets(position,timeout=max(5,self.settings.metadata_timeout_seconds),cached=False)
                if position.offset==OFFSET_INVALID:
                    position.offset=low
                elif not low<=position.offset<=high:
                    raise ValueError()
            consumer.assign(committed)
        except Exception:
            raise KafkaFailure(KafkaFailureCode.CONSUMPTION_FAILED,transient=False) from None
        with self._lock:
            self._owned = {(p.topic, p.partition) for p in committed}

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
                    for attempt in range(1,self.settings.infrastructure_max_attempts+1):
                        try:
                            require_topic(consumer.list_topics(timeout=self.settings.metadata_timeout_seconds), REQUEST_TOPIC)
                            producer.check_connection()
                            self.recovery.check_connection(self._stop,monotonic()+self.settings.processing_timeout_seconds)
                            break
                        except Exception as failure:
                            error=failure if isinstance(failure,KafkaFailure) else KafkaFailure(KafkaFailureCode.CONNECTION_FAILED)
                            # Storage already owns a bounded retry budget; do not multiply it here.
                            if error.code in {KafkaFailureCode.STORAGE_UNAVAILABLE,KafkaFailureCode.STORAGE_INTEGRITY} or not error.transient or attempt==self.settings.infrastructure_max_attempts:
                                raise error from None
                            event(logging.WARNING,error.code.value,phase='connection',attempt=attempt)
                            if self._stop.wait(self.retry.delay(attempt)):
                                raise KafkaFailure(KafkaFailureCode.STOPPED)
                    with self._lock:
                        self._connected = True
                        self._last_check = monotonic()
                    next_check = monotonic() + self.settings.metadata_interval_seconds
                if self.recovery.drain_one(producer,self._stop,monotonic()+self.settings.processing_timeout_seconds):
                    raise KafkaFailure(KafkaFailureCode.DEAD_LETTERED,transient=False)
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
                with record_span(message.key()) as observation:
                    deadline = monotonic() + self.settings.processing_timeout_seconds
                    dead_lettered = self.recovery.handle(message.topic(),message.partition(),message.offset(),message.key(),message.value(),
                                         producer,self._stop,deadline)
                    if self._stop.is_set():
                        break
                    if monotonic() >= deadline:
                        raise KafkaFailure(KafkaFailureCode.PROCESSING_TIMEOUT)
                    # Commit only this record's next offset, never the consumer's fetched/stored positions.
                    expected = TopicPartition(message.topic(), message.partition(), message.offset() + 1)
                    for attempt in range(1,self.settings.infrastructure_max_attempts+1):
                        try:
                            result = consumer.commit(offsets=[expected], asynchronous=False)
                            if (len(result) != 1 or result[0].error is not None or result[0].topic != expected.topic
                                or result[0].partition != expected.partition or result[0].offset != expected.offset):
                                raise ValueError("Offset commit not confirmed")
                            break
                        except Exception:
                            event(logging.WARNING,'COMMIT_FAILED',phase='offset',attempt=attempt)
                            if attempt==self.settings.infrastructure_max_attempts or monotonic()>=deadline:
                                raise KafkaFailure(KafkaFailureCode.COMMIT_FAILED) from None
                            if self._stop.wait(min(self.retry.delay(attempt),max(0,deadline-monotonic()))):
                                raise KafkaFailure(KafkaFailureCode.STOPPED)
                    observation["outcome"]="dead_lettered" if dead_lettered else "acknowledged"
                    if dead_lettered:
                        # Confirmed DLQ is a committed disposition, not a skipped input; stop for intervention.
                        raise KafkaFailure(KafkaFailureCode.DEAD_LETTERED,transient=False)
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
