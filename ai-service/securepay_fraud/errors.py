"""Allowlisted failures, safe to report without input values or original exception text."""
from enum import StrEnum


class FailureCode(StrEnum):
    CONFIGURATION_INVALID = "CONFIGURATION_INVALID"
    ARTIFACT_UNAVAILABLE = "ARTIFACT_UNAVAILABLE"
    ARTIFACT_TOO_LARGE = "ARTIFACT_TOO_LARGE"
    ARTIFACT_DIGEST_MISMATCH = "ARTIFACT_DIGEST_MISMATCH"
    METADATA_INVALID = "METADATA_INVALID"
    MODEL_INCOMPATIBLE = "MODEL_INCOMPATIBLE"
    UNSUPPORTED_INPUT = "UNSUPPORTED_INPUT"
    INVALID_INPUT = "INVALID_INPUT"
    INFERENCE_FAILED = "INFERENCE_FAILED"
    NOT_READY = "NOT_READY"


class FraudServiceError(RuntimeError):
    def __init__(self, code: FailureCode):
        self.code = code
        super().__init__(code.value)
