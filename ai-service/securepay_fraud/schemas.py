"""Internal input/result contracts; intentionally not a public HTTP prediction API."""
from decimal import Decimal, InvalidOperation
from enum import StrEnum
from typing import Annotated, Literal
from pydantic import BaseModel, ConfigDict, Field, field_validator
from .config import MAX_MONEY

Money = Annotated[Decimal, Field(ge=0, le=MAX_MONEY, max_digits=19, decimal_places=2, allow_inf_nan=False)]


class TransferFeatures(BaseModel):
    model_config = ConfigDict(frozen=True, extra="forbid", hide_input_in_errors=True)
    amount: Annotated[Money, Field(gt=0, repr=False)]
    sender_balance: Money = Field(repr=False)
    recipient_balance: Money = Field(repr=False)

    @field_validator("amount", "sender_balance", "recipient_balance", mode="before")
    @classmethod
    def finite_money(cls, value):
        if isinstance(value, bool) or not isinstance(value, (str, int, float, Decimal)):
            raise ValueError("Invalid monetary input")
        try:
            result = Decimal(str(value))
        except (InvalidOperation, ValueError):
            raise ValueError("Invalid monetary input") from None
        if not result.is_finite():
            raise ValueError("Monetary inputs must be finite")
        return result


class Decision(StrEnum):
    LOW_RISK = "LOW_RISK"
    REVIEW_REQUIRED = "REVIEW_REQUIRED"


class Prediction(BaseModel):
    model_config = ConfigDict(frozen=True, extra="forbid", hide_input_in_errors=True)
    outcome: Decision
    risk_score: float = Field(ge=0, le=1, allow_inf_nan=False)
    threshold: Decimal
    model_version: str
    model_sha256: str


class HealthResponse(BaseModel):
    status: Literal["UP", "READY", "NOT_READY"]
