"""Bounded recovery around the durable store; never substitutes a DLQ for an assessment."""
import logging
from time import monotonic
from .kafka.errors import KafkaFailure, KafkaFailureCode
from .kafka.processor import PreparedAssessment
from .kafka.retry import RetryPolicy
from .kafka.dead_letter import DLQ_TOPIC
from .storage.store import Pending, StorageFailure
from .risk_logging import event


class RecoveryCoordinator:
    def __init__(self, store, processor, settings, retry=None):
        self.store, self.processor, self.settings = store, processor, settings
        self.retry = retry or RetryPolicy(settings.retry_base_seconds, settings.retry_max_seconds)
        self.ready = False
        self._publication_failed = False

    def _wait(self, stop, seconds, deadline):
        if monotonic() >= deadline:
            self.ready = False
            raise KafkaFailure(KafkaFailureCode.PROCESSING_TIMEOUT)
        if stop.wait(min(seconds, max(0, deadline-monotonic()))):
            raise KafkaFailure(KafkaFailureCode.STOPPED)

    def _database(self, function, stop, deadline):
        for attempt in range(1, self.settings.infrastructure_max_attempts+1):
            self._wait(stop,0,deadline)
            try:
                value = function()
                self.ready = not self._publication_failed
                return value
            except StorageFailure as failure:
                self.ready = False
                event(logging.WARNING, failure.code.value, phase='storage',attempt=attempt,
                      max_attempts=self.settings.infrastructure_max_attempts)
                if not failure.transient or attempt == self.settings.infrastructure_max_attempts:
                    raise
                delay = self.retry.delay(attempt)
                self._wait(stop,delay,deadline)

    def check_connection(self, stop, deadline):
        self._database(self.store.check_connection, stop, deadline)

    def _publish(self, identity, producer, stop, deadline):
        while not stop.is_set():
            claimed = self._database(lambda:self.store.claim(identity),stop,deadline)
            if isinstance(claimed,Pending):
                self._wait(stop,claimed.delay,deadline)
                continue
            if claimed.done:
                self._publication_failed = False
                self.ready = True
                return claimed.topic
            if claimed.token is None:
                raise KafkaFailure(KafkaFailureCode.STORAGE_INTEGRITY,transient=False)
            self._wait(stop,0,deadline)
            try:
                producer.publish(PreparedAssessment(claimed.key,claimed.value,claimed.topic),stop,deadline)
            except KafkaFailure as failure:
                self._publication_failed = True
                self.ready = False
                if failure.code in {KafkaFailureCode.STOPPED,KafkaFailureCode.PROCESSING_TIMEOUT}:
                    raise
                if failure.code not in {KafkaFailureCode.PUBLICATION_FAILED,KafkaFailureCode.DELIVERY_UNCONFIRMED}:
                    raise
                event(logging.WARNING,failure.code.value,phase='publication',attempt=claimed.attempts)
                pending = self._database(lambda:self.store.failed_delivery(claimed,failure),stop,deadline)
                self.ready = False
                self._wait(stop,pending.delay,deadline)
                continue
            if stop.is_set():
                raise KafkaFailure(KafkaFailureCode.STOPPED)
            self._database(lambda:self.store.confirm(claimed),stop,deadline)
            self._publication_failed = False
            self.ready = True
            event(logging.INFO,'DELIVERY_CONFIRMED',kind='assessment' if 'fraud-assessments' in claimed.topic else 'dead-letter')
            return claimed.topic
        raise KafkaFailure(KafkaFailureCode.STOPPED)

    def handle(self, topic, partition, offset, key, value, producer, stop, deadline):
        while not stop.is_set():
            prepared = self._database(lambda:self.store.prepare(topic,partition,offset,key,value,self.processor),stop,deadline)
            if isinstance(prepared, Pending):
                # A latched unavailable model needs a restart, not repeated calls that exhaust every job.
                if not self.processor.predictor.ready:
                    self.ready = False
                    raise KafkaFailure(KafkaFailureCode.INFERENCE_FAILED)
                self._wait(stop,prepared.delay,deadline)
                continue
            try:
                topic = self._publish(prepared.id,producer,stop,deadline)
                return topic == DLQ_TOPIC
            except KafkaFailure as failure:
                if failure.code != KafkaFailureCode.LEASE_LOST:
                    raise
                self._wait(stop,self.retry.delay(1),deadline)
        raise KafkaFailure(KafkaFailureCode.STOPPED)

    def drain_one(self, producer, stop, deadline):
        """Recover committed work independently of source offsets; never commits a Kafka input."""
        output = self._database(self.store.due_output,stop,deadline)
        if output:
            return self._publish(output,producer,stop,deadline) == DLQ_TOPIC
        request = self._database(self.store.due_request,stop,deadline)
        if request:
            return self.handle(*request,producer,stop,deadline)
