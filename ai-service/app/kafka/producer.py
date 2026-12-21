"""One bounded publication at a time; only a successful delivery callback is an ack."""
from threading import Event
from time import monotonic
from confluent_kafka import Producer, KafkaError
from securepay_fraud.events import parse_event
from .config import ASSESSMENT_TOPIC, KafkaSettings, SanitizedKafkaLogger, require_topic
from .errors import KafkaFailure, KafkaFailureCode
from .processor import PreparedAssessment
from .dead_letter import DeadLetterEvent, DLQ_TOPIC


class AssessmentProducer:
    def __init__(self, settings: KafkaSettings, client_factory=Producer):
        self.settings = settings
        self.client = client_factory(settings.producer_config(), logger=SanitizedKafkaLogger())

    def check_connection(self):
        try:
            metadata = self.client.list_topics(timeout=self.settings.metadata_timeout_seconds)
            for topic in (ASSESSMENT_TOPIC, DLQ_TOPIC):
                require_topic(metadata, topic)
        except Exception:
            raise KafkaFailure(KafkaFailureCode.CONNECTION_FAILED) from None

    def publish(self, assessment: PreparedAssessment, stop: Event, deadline: float):
        delivered = Event()
        outcome = []
        def on_delivery(error, message):
            outcome.append(error)
            delivered.set()
        try:
            if assessment.topic == ASSESSMENT_TOPIC:
                parsed = parse_event(assessment.value, "assessment")
                expected = str(parsed.paymentId)
            elif assessment.topic == DLQ_TOPIC:
                parsed = DeadLetterEvent.model_validate_json(assessment.value)
                expected = str(parsed.paymentId or parsed.eventId)
            else:
                raise KafkaFailure(KafkaFailureCode.PUBLICATION_FAILED, transient=False)
            if expected != assessment.key or stop.is_set():
                raise KafkaFailure(KafkaFailureCode.STOPPED)
            self.client.produce(assessment.topic, key=assessment.key.encode("utf-8"),
                                value=assessment.value, on_delivery=on_delivery)
            deadline = min(deadline, monotonic() + self.settings.delivery_timeout_seconds + 1)
            while not delivered.is_set():
                if stop.is_set():
                    raise KafkaFailure(KafkaFailureCode.STOPPED)
                remaining = deadline - monotonic()
                if remaining <= 0:
                    raise KafkaFailure(KafkaFailureCode.DELIVERY_UNCONFIRMED)
                self.client.poll(min(0.1, remaining))
            if outcome[0] is not None:
                error = outcome[0]
                transient = True
                if hasattr(error, 'retriable'):
                    transient = error.retriable() or error.code() in {
                        KafkaError._MSG_TIMED_OUT, KafkaError._TRANSPORT, KafkaError._TIMED_OUT,
                        KafkaError._ALL_BROKERS_DOWN}
                raise KafkaFailure(KafkaFailureCode.PUBLICATION_FAILED, transient=transient)
        except KafkaFailure:
            raise
        except Exception:
            raise KafkaFailure(KafkaFailureCode.PUBLICATION_FAILED) from None

    def close(self):
        try:
            if self.client.flush(self.settings.delivery_timeout_seconds + 1) != 0:
                raise KafkaFailure(KafkaFailureCode.SHUTDOWN_FAILED)
        except Exception:
            raise KafkaFailure(KafkaFailureCode.SHUTDOWN_FAILED) from None
