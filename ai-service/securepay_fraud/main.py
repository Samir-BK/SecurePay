"""Health-only FastAPI application; no public prediction, training or registry endpoints."""
from contextlib import asynccontextmanager
from dataclasses import dataclass
import logging
from fastapi import FastAPI
from fastapi.responses import JSONResponse
from .config import Settings
from .errors import FailureCode, FraudServiceError
from .model_loader import load_trusted_model
from .predictor import Predictor
from .schemas import HealthResponse, TransferFeatures

logger = logging.getLogger(__name__)


@dataclass
class RuntimeState:
    predictor: Predictor | None = None

    @property
    def ready(self):
        return self.predictor is not None and self.predictor.ready


def create_app(settings: Settings | None = None) -> FastAPI:
    state = RuntimeState()

    @asynccontextmanager
    async def lifespan(app):
        state.predictor = None
        try:
            try:
                configured = settings if settings is not None else Settings.from_environment()
            except Exception:
                raise FraudServiceError(FailureCode.CONFIGURATION_INVALID) from None
            predictor = Predictor(load_trusted_model(configured))
            # Probe the same validated probability path once before advertising readiness.
            predictor.predict(TransferFeatures(amount="1.00", sender_balance="1.00", recipient_balance="0.00"))
            state.predictor = predictor
        except FraudServiceError as failure:
            logger.error("Fraud model startup unavailable code=%s", failure.code.value)
        except Exception:
            logger.error("Fraud model startup unavailable code=%s", FailureCode.MODEL_INCOMPATIBLE.value)
        try:
            yield
        finally:
            state.predictor = None

    application = FastAPI(title="SecurePay fraud inference foundation", lifespan=lifespan,
                          docs_url=None, redoc_url=None, openapi_url=None, redirect_slashes=False)
    application.state.runtime = state

    @application.get("/health", response_model=HealthResponse)
    def health():
        return HealthResponse(status="UP")

    @application.get("/ready", response_model=HealthResponse)
    def ready():
        if not state.ready:
            return JSONResponse(status_code=503, content={"status": "NOT_READY"})
        return HealthResponse(status="READY")

    return application


app = create_app()
