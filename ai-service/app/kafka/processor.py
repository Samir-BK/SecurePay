"""Pure request validation/inference/serialization. No Kafka calls or financial writes."""
from dataclasses import dataclass
from datetime import datetime, timezone
from decimal import Decimal
import json
from uuid import UUID, uuid5
from securepay_fraud.config import Settings
from securepay_fraud.events import FraudAssessedV2, parse_event, wire_probability
from securepay_fraud.predictor import Predictor
from .config import REQUEST_TOPIC, ASSESSMENT_TOPIC
from .errors import KafkaFailure, KafkaFailureCode

# Stable public namespace. Event identity is independent of Kafka partition/offset/process.
RESULT_NAMESPACE = UUID("b9b8c6b0-6aa6-4b13-87b4-495207eac534")


@dataclass(frozen=True)
class PreparedAssessment:
    key: str
    value: bytes
    topic: str = ASSESSMENT_TOPIC


class AssessmentProcessor:
    def __init__(self, predictor: Predictor, settings: Settings, clock=None):
        self.predictor = predictor
        self.settings = settings
        self.clock = clock or (lambda: datetime.now(timezone.utc))

    def process(self, topic: str, key: bytes, value: bytes) -> PreparedAssessment:
        try:
            if topic != REQUEST_TOPIC or not isinstance(key, bytes):
                raise ValueError("Wrong routing")
            request = parse_event(value, "request")
            if key.decode("utf-8", errors="strict") != str(request.paymentId):
                raise ValueError("Wrong payment key")
        except Exception:
            raise KafkaFailure(KafkaFailureCode.INVALID_REQUEST) from None
        p = request.payload
        if (p.expectedModelVersion != self.settings.model_version
            or p.expectedModelDigest != self.settings.expected_sha256
            or Decimal(p.threshold) != self.settings.policy_threshold):
            raise KafkaFailure(KafkaFailureCode.MODEL_MISMATCH)
        if datetime.fromisoformat(p.assessmentDeadline) <= self.clock():
            raise KafkaFailure(KafkaFailureCode.EXPIRED_REQUEST)
        if not p.model_eligible:
            raise KafkaFailure(KafkaFailureCode.UNSUPPORTED_INPUT)
        try:
            prediction = self.predictor.predict(p.features())
            if (prediction.model_version != self.settings.model_version
                or prediction.model_sha256 != self.settings.expected_sha256
                or prediction.threshold != self.settings.policy_threshold):
                raise ValueError("Prediction identity mismatch")
            score = wire_probability(prediction.risk_score)
            # Conservative wire rounding can escalate LOW_RISK to review, never the reverse.
            outcome = "REVIEW_REQUIRED" if (prediction.outcome == "REVIEW_REQUIRED"
                        or Decimal(score) >= self.settings.policy_threshold) else "LOW_RISK"
            if datetime.fromisoformat(p.assessmentDeadline) <= self.clock():
                raise KafkaFailure(KafkaFailureCode.EXPIRED_REQUEST)
            result = FraudAssessedV2.model_validate({
                "eventId": str(uuid5(RESULT_NAMESPACE, f"v2:{request.paymentId}:{p.assessmentId}:{p.assessmentGeneration}:{request.eventId}")),
                "eventType": "FraudAssessmentCompleted.v2", "schemaVersion": 2, "producer": "securepay-fraud",
                # Logical snapshot time anchor, not an asserted physical inference completion time.
                "occurredAt": request.occurredAt, "paymentId": str(request.paymentId),
                "correlationId": str(request.paymentId), "causationId": str(request.eventId),
                "aggregateType": "FRAUD_ASSESSMENT", "aggregateId": str(p.assessmentId),
                "aggregateVersion": 1, "sequence": 1,
                "payload": {"assessmentId": str(p.assessmentId), "assessmentGeneration": p.assessmentGeneration,
                            "requestFingerprint": p.requestFingerprint, "acceptedPaymentVersion": p.acceptedPaymentVersion,
                            "policyVersion": p.policyVersion, "modelVersion": prediction.model_version,
                            "modelDigest": prediction.model_sha256, "outcome": outcome,
                            "riskScore": score, "threshold": p.threshold, "reasonCodes": [], "errorCode": None}})
            result.validate_request(request)
            data = json.dumps(result.model_dump(mode="json"), sort_keys=True, separators=(",", ":"), ensure_ascii=True).encode("utf-8")
            return PreparedAssessment(str(request.paymentId), data)
        except KafkaFailure:
            raise
        except Exception:
            # Never emit a transient ERROR result which could change bytes for this identity on replay.
            raise KafkaFailure(KafkaFailureCode.INFERENCE_FAILED) from None
