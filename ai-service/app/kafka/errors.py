"""Sanitized transport failure codes; never log raw records or client exceptions."""
from enum import StrEnum


class KafkaFailureCode(StrEnum):
    STORAGE_UNAVAILABLE = "STORAGE_UNAVAILABLE"
    STORAGE_INTEGRITY = "STORAGE_INTEGRITY"
    DEAD_LETTERED = "DEAD_LETTERED"
    DELIVERY_HELD = "DELIVERY_HELD"
    LEASE_LOST = "LEASE_LOST"
    INVALID_REQUEST = "INVALID_REQUEST"
    MODEL_MISMATCH = "MODEL_MISMATCH"
    EXPIRED_REQUEST = "EXPIRED_REQUEST"
    UNSUPPORTED_INPUT = "UNSUPPORTED_INPUT"
    INFERENCE_FAILED = "INFERENCE_FAILED"
    PUBLICATION_FAILED = "PUBLICATION_FAILED"
    DELIVERY_UNCONFIRMED = "DELIVERY_UNCONFIRMED"
    COMMIT_FAILED = "COMMIT_FAILED"
    CONSUMPTION_FAILED = "CONSUMPTION_FAILED"
    CONNECTION_FAILED = "CONNECTION_FAILED"
    PROCESSING_TIMEOUT = "PROCESSING_TIMEOUT"
    STOPPED = "STOPPED"
    SHUTDOWN_FAILED = "SHUTDOWN_FAILED"
    SHUTDOWN_TIMEOUT = "SHUTDOWN_TIMEOUT"
    UNEXPECTED_FAILURE = "UNEXPECTED_FAILURE"


class KafkaFailure(RuntimeError):
    def __init__(self, code: KafkaFailureCode, *, transient=None):
        self.code = code
        self.transient = transient if transient is not None else code in {
            KafkaFailureCode.INFERENCE_FAILED,KafkaFailureCode.PUBLICATION_FAILED,KafkaFailureCode.DELIVERY_UNCONFIRMED,
            KafkaFailureCode.COMMIT_FAILED,KafkaFailureCode.CONNECTION_FAILED,KafkaFailureCode.STORAGE_UNAVAILABLE,
            KafkaFailureCode.LEASE_LOST}
        super().__init__(code.value)
