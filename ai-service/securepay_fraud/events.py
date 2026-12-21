"""Versioned internal wire schemas. No Kafka client or event publication is implemented."""
from datetime import datetime
from decimal import Decimal
from typing import Annotated, Literal
from uuid import UUID
import json

from pydantic import BaseModel, BeforeValidator, ConfigDict, Field, StrictInt, field_validator, model_validator
from .schemas import TransferFeatures


def canonical_uuid(value):
    if isinstance(value, UUID):
        return value
    if not isinstance(value, str) or str(UUID(value)) != value:
        raise ValueError("Canonical UUID required")
    return UUID(value)


def utc_timestamp(value):
    if not isinstance(value, str) or not value.endswith("Z"):
        raise ValueError("UTC timestamp required")
    datetime.fromisoformat(value)
    return value


Id = Annotated[UUID, BeforeValidator(canonical_uuid)]
Timestamp = Annotated[str, BeforeValidator(utc_timestamp)]
Money = Annotated[str, Field(strict=True, pattern=r"^(0|[1-9][0-9]{0,16})\.[0-9]{2}$")]
Probability = Annotated[str, Field(strict=True, pattern=r"^(0\.[0-9]{6}|1\.000000)$")]
Digest = Annotated[str, Field(strict=True, pattern=r"^[0-9a-f]{64}$")]
Version = Annotated[str, Field(strict=True, min_length=1, max_length=64, pattern=r"\S")]
NonnegativeInt = Annotated[StrictInt, Field(ge=0, le=9223372036854775807)]
Generation = Annotated[StrictInt, Field(gt=0, le=2147483647)]


class WireModel(BaseModel):
    model_config = ConfigDict(frozen=True, extra="forbid", hide_input_in_errors=True)

    @field_validator("schemaVersion", mode="before", check_fields=False)
    @classmethod
    def exact_schema_version(cls, value):
        if type(value) is not int:
            raise ValueError("Integer schema version required")
        return value


class RequestPayloadV2(WireModel):
    paymentType: Literal["TRANSFER"]
    sourceAccountId: Id
    destinationAccountId: Id
    amount: Money
    senderBalance: Money
    recipientBalance: Money
    currency: Literal["EUR"]
    requestFingerprint: Digest
    acceptedPaymentVersion: NonnegativeInt
    assessmentId: Id
    assessmentGeneration: Generation
    policyVersion: Version
    expectedModelVersion: Version
    expectedModelDigest: Digest
    threshold: Probability
    assessmentDeadline: Timestamp

    @model_validator(mode="after")
    def financial_contract(self):
        if self.sourceAccountId == self.destinationAccountId or Decimal(self.amount) <= 0:
            raise ValueError("Distinct accounts and positive amount required")
        return self

    @property
    def model_eligible(self):
        return Decimal(self.amount) <= Decimal(self.senderBalance)

    def features(self) -> TransferFeatures:
        if not self.model_eligible:
            raise ValueError("Transfer is outside the trained model eligibility domain")
        return TransferFeatures(amount=self.amount, sender_balance=self.senderBalance,
                                recipient_balance=self.recipientBalance)


class Envelope(WireModel):
    eventId: Id
    occurredAt: Timestamp
    paymentId: Id
    correlationId: Id
    aggregateId: Id
    aggregateVersion: NonnegativeInt
    sequence: Annotated[StrictInt, Field(gt=0, le=9223372036854775807)]

    @model_validator(mode="after")
    def correlation(self):
        if self.paymentId != self.correlationId:
            raise ValueError("Payment correlation mismatch")
        return self


class PaymentRequestedV2(Envelope):
    eventType: Literal["PaymentRequested.v2"]
    schemaVersion: Literal[2]
    producer: Literal["securepay-backend"]
    causationId: None
    aggregateType: Literal["PAYMENT"]
    payload: RequestPayloadV2

    @model_validator(mode="after")
    def request_binding(self):
        if self.aggregateId != self.paymentId or self.aggregateVersion != self.payload.acceptedPaymentVersion:
            raise ValueError("Request aggregate mismatch")
        if datetime.fromisoformat(self.payload.assessmentDeadline) <= datetime.fromisoformat(self.occurredAt):
            raise ValueError("Assessment deadline must follow request occurrence")
        return self


class AssessmentPayloadV2(WireModel):
    assessmentId: Id
    assessmentGeneration: Generation
    requestFingerprint: Digest
    acceptedPaymentVersion: NonnegativeInt
    policyVersion: Version
    modelVersion: Version | None
    modelDigest: Digest | None
    outcome: Literal["LOW_RISK", "REVIEW_REQUIRED", "ERROR"]
    riskScore: Probability | None
    threshold: Probability
    reasonCodes: Annotated[list[Annotated[str, Field(strict=True, pattern=r"^[A-Z0-9_]{1,64}$")]], Field(max_length=10)]
    errorCode: Literal["MODEL_UNAVAILABLE", "FEATURE_UNAVAILABLE", "EVALUATION_FAILED"] | None

    @model_validator(mode="after")
    def decision_contract(self):
        if (self.modelVersion is None) != (self.modelDigest is None):
            raise ValueError("Model identity must be complete")
        if self.outcome == "ERROR":
            if self.riskScore is not None or self.errorCode is None:
                raise ValueError("Errors cannot carry a probability or approval")
        else:
            if self.riskScore is None or self.errorCode is not None or self.modelVersion is None:
                raise ValueError("Successful assessment requires probability and model identity")
            if self.outcome == "LOW_RISK" and Decimal(self.riskScore) >= Decimal(self.threshold):
                raise ValueError("Threshold equality requires review")
        return self


class FraudAssessedV2(Envelope):
    # Keep the existing backend event name; 'fraud-assessed' describes this contract.
    eventType: Literal["FraudAssessmentCompleted.v2"]
    schemaVersion: Literal[2]
    producer: Literal["securepay-fraud"]
    causationId: Id
    aggregateType: Literal["FRAUD_ASSESSMENT"]
    aggregateVersion: Literal[1]
    sequence: Literal[1]
    payload: AssessmentPayloadV2

    @field_validator("aggregateVersion", "sequence", mode="before")
    @classmethod
    def exact_integer_identity(cls, value):
        if type(value) is not int:
            raise ValueError("Integer identity required")
        return value

    @model_validator(mode="after")
    def assessment_binding(self):
        if self.aggregateId != self.payload.assessmentId:
            raise ValueError("Assessment aggregate mismatch")
        return self

    def validate_request(self, request: PaymentRequestedV2):
        p, r = self.payload, request.payload
        if (self.paymentId != request.paymentId or self.causationId != request.eventId
            or p.assessmentId != r.assessmentId or p.assessmentGeneration != r.assessmentGeneration
            or p.requestFingerprint != r.requestFingerprint or p.acceptedPaymentVersion != r.acceptedPaymentVersion
            or p.policyVersion != r.policyVersion or p.threshold != r.threshold
            or (p.modelVersion is not None and (p.modelVersion != r.expectedModelVersion or p.modelDigest != r.expectedModelDigest))):
            raise ValueError("Assessment/request correlation mismatch")
        if p.outcome == "LOW_RISK" and not r.model_eligible:
            raise ValueError("Unsupported transfer cannot receive automatic low-risk approval")
        return self


class UnsupportedEventVersion(ValueError):
    pass


def _unique_object(pairs):
    result = {}
    for key, value in pairs:
        if key in result:
            raise ValueError("Duplicate event field")
        result[key] = value
    return result


def parse_event(data: bytes, kind: Literal["request", "assessment"]):
    """Strict UTF-8 bounded JSON. v1 cannot supply trusted features/threshold to this runtime."""
    if not isinstance(data, bytes) or not 0 < len(data) <= 65536:
        raise ValueError("Invalid event size")
    def reject_constant(_):
        raise ValueError("Nonfinite JSON constant")
    value = json.loads(data.decode("utf-8", errors="strict"), object_pairs_hook=_unique_object,
                       parse_constant=reject_constant)
    if not isinstance(value, dict):
        raise ValueError("Event object required")
    version = value.get("schemaVersion")
    if type(version) is not int or version != 2:
        raise UnsupportedEventVersion("Version 2 required; legacy events have no trusted balance snapshots/threshold")
    if kind == "request":
        return PaymentRequestedV2.model_validate(value)
    if kind == "assessment":
        return FraudAssessedV2.model_validate(value)
    raise ValueError("Unknown event kind")


def wire_probability(value) -> str:
    """Ceil only at the six-decimal wire boundary; never round a review score down."""
    from decimal import ROUND_CEILING
    if isinstance(value, bool):
        raise ValueError("Invalid probability")
    score = Decimal(str(value))
    if not score.is_finite() or not 0 <= score <= 1:
        raise ValueError("Invalid probability")
    return format(score.quantize(Decimal("0.000001"), rounding=ROUND_CEILING), ".6f")
