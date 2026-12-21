"""Safe diagnostic contract. No original payload, key, headers, stack trace or balances."""
from datetime import datetime, timezone
import hashlib
import json
from typing import Literal
from uuid import UUID, uuid5
from pydantic import Field
from securepay_fraud.events import WireModel, Id, Timestamp, Digest

DLQ_TOPIC = "securepay.payment-requests.v1.dlq"
DLQ_NAMESPACE = UUID("d7456735-cfa8-4210-8d85-ed8325f53143")
REASONS = {"INVALID_REQUEST", "MODEL_MISMATCH", "EXPIRED_REQUEST", "UNSUPPORTED_INPUT", "RETRY_EXHAUSTED", "CONFLICTING_PAYLOAD"}


class DeadLetterEvent(WireModel):
    eventId: Id
    eventType: Literal["FraudRequestDeadLettered.v1"]
    schemaVersion: Literal[1]
    producer: Literal["securepay-fraud"]
    occurredAt: Timestamp
    sourceTopic: Literal["securepay.payment-requests.v1"]
    sourcePartition: int = Field(ge=0, strict=True)
    sourceOffset: str = Field(pattern=r"^(0|[1-9][0-9]{0,18})$", strict=True)
    requestEventId: Id | None
    paymentId: Id | None
    assessmentId: Id | None
    bodySha256: Digest | None
    keySha256: Digest | None
    reasonCode: Literal["INVALID_REQUEST", "MODEL_MISMATCH", "EXPIRED_REQUEST", "UNSUPPORTED_INPUT", "RETRY_EXHAUSTED", "CONFLICTING_PAYLOAD"]
    assessmentMayExist: bool = Field(strict=True)
    redriveRequired: Literal[True]


def digest(value):
    return None if value is None else hashlib.sha256(value).digest()


def safe_ids(value):
    """Best-effort untrusted pointers only; duplicate keys or malformed data disclose no raw values."""
    def unique(pairs):
        result = {}
        for key, item in pairs:
            if key in result:
                raise ValueError()
            result[key] = item
        return result
    def uid(raw):
        try:
            if isinstance(raw, str) and str(UUID(raw)) == raw:
                return UUID(raw)
        except ValueError:
            pass
        return None
    try:
        if not isinstance(value, bytes) or len(value) > 65536:
            return (None, None, None)
        data = json.loads(value.decode('utf-8'), object_pairs_hook=unique)
        payload = data.get('payload', {})
        return uid(data.get('eventId')), uid(data.get('paymentId')), uid(payload.get('assessmentId'))
    except Exception:
        return (None, None, None)


def diagnostic(topic, partition, offset, key, body, reason, *, assessment_may_exist=False):
    request, payment, assessment = safe_ids(body)
    body_hash, key_hash = digest(body), digest(key)
    # Known event IDs deduplicate across offsets; otherwise the broker pointer is the identity.
    identity = str(request) if request else f"{partition}:{offset}"
    event_id = uuid5(DLQ_NAMESPACE, f"{topic}:{identity}:{body_hash.hex() if body_hash else 'null'}:{key_hash.hex() if key_hash else 'null'}:{reason}")
    event = DeadLetterEvent(eventId=event_id, eventType="FraudRequestDeadLettered.v1", schemaVersion=1,
        producer="securepay-fraud", occurredAt=datetime.now(timezone.utc).isoformat().replace('+00:00', 'Z'),
        sourceTopic=topic, sourcePartition=partition, sourceOffset=str(offset), requestEventId=request,
        paymentId=payment, assessmentId=assessment, bodySha256=body_hash.hex() if body_hash else None,
        keySha256=key_hash.hex() if key_hash else None, reasonCode=reason,
        assessmentMayExist=assessment_may_exist, redriveRequired=True)
    data = json.dumps(event.model_dump(mode='json'), sort_keys=True, separators=(',', ':')).encode()
    return event_id, str(payment or event_id), data
