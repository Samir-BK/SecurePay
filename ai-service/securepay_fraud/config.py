"""Explicit local artifact configuration. No auto-discovery, MLflow or permissive fallback."""
import os
from decimal import Decimal
from pathlib import Path
from pydantic import BaseModel, ConfigDict, Field, StrictStr, field_validator

FEATURE_ORDER = ("amount", "sender_balance", "recipient_balance")
POSITIVE_CLASS = 1
POLICY_THRESHOLD = Decimal("0.25")
SKLEARN_VERSION = "1.10.0"
MAX_MONEY = Decimal("99999999999999999.99")
MAX_MODEL_BYTES = 128 * 1024 * 1024
MAX_METADATA_BYTES = 1024 * 1024


class Settings(BaseModel):
    model_config = ConfigDict(frozen=True, extra="forbid", hide_input_in_errors=True)
    model_path: Path = Field(repr=False)
    metadata_path: Path = Field(repr=False)
    expected_sha256: StrictStr = Field(pattern=r"^[0-9a-f]{64}$", repr=False)
    model_version: StrictStr = Field(pattern=r"^[A-Za-z0-9][A-Za-z0-9._-]{0,63}$")
    policy_threshold: Decimal = Field(default=POLICY_THRESHOLD, allow_inf_nan=False)
    # Optional independent pin for metadata as well as the mandatory model pin.
    expected_metadata_sha256: StrictStr | None = Field(default=None, pattern=r"^[0-9a-f]{64}$", repr=False)

    @field_validator("policy_threshold")
    @classmethod
    def approved_threshold(cls, value):
        if value != POLICY_THRESHOLD:
            raise ValueError("Only the approved 0.25 policy threshold is supported")
        return value

    @classmethod
    def from_environment(cls):
        names = {
            "model_path": "FRAUD_MODEL_PATH",
            "metadata_path": "FRAUD_METADATA_PATH",
            "expected_sha256": "FRAUD_EXPECTED_SHA256",
            "model_version": "FRAUD_MODEL_VERSION",
            "policy_threshold": "FRAUD_POLICY_THRESHOLD",
            "expected_metadata_sha256": "FRAUD_EXPECTED_METADATA_SHA256",
        }
        return cls.model_validate({key: os.environ[name] for key, name in names.items() if name in os.environ})
