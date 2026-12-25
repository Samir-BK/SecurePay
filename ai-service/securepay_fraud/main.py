"""Internal inference lifecycle with opt-in Kafka processing and health-only HTTP endpoints."""
import asyncio
from contextlib import asynccontextmanager
from dataclasses import dataclass
import logging
from fastapi import FastAPI, Request
from fastapi.responses import JSONResponse, Response
from app.kafka.config import KafkaSettings
from app.kafka.consumer import KafkaWorker
from app.kafka.processor import AssessmentProcessor
from app.kafka.retry import RetryPolicy
from app.recovery import RecoveryCoordinator
from app.storage.config import DatabaseSettings
from app.storage.store import RiskStore
from .config import Settings
from .errors import FailureCode, FraudServiceError
from .model_loader import load_trusted_model
from .predictor import Predictor
from .schemas import HealthResponse, TransferFeatures

from app import observability as obs

logger = logging.getLogger(__name__)


@dataclass
class RuntimeState:
    predictor: Predictor | None = None
    worker: KafkaWorker | None = None
    kafka_required: bool = False
    shutting_down: bool = False

    @property
    def ready(self):
        if self.shutting_down or (self.kafka_required and (self.worker is None or not self.worker.ready)):
            return False
        return self.predictor is not None and self.predictor.ready


def build_kafka_worker(kafka: KafkaSettings, predictor: Predictor, model: Settings):
    retry = RetryPolicy(kafka.retry_base_seconds,kafka.retry_max_seconds)
    store = RiskStore(DatabaseSettings.from_environment(),kafka,retry)
    recovery = RecoveryCoordinator(store,AssessmentProcessor(predictor,model),kafka,retry)
    return KafkaWorker(kafka,recovery)


def create_app(settings: Settings | None = None, kafka_settings: KafkaSettings | None = None) -> FastAPI:
    state = RuntimeState()
    metrics_access=obs.MetricsAccess()

    @asynccontextmanager
    async def lifespan(app):
        state.predictor = None
        state.worker = None
        state.shutting_down = False
        phase = "MODEL_INCOMPATIBLE"
        try:
            try:
                configured = settings if settings is not None else Settings.from_environment()
                kafka = kafka_settings if kafka_settings is not None else KafkaSettings.from_environment()
            except Exception:
                raise FraudServiceError(FailureCode.CONFIGURATION_INVALID) from None
            state.kafka_required = kafka.enabled
            predictor = Predictor(load_trusted_model(configured))
            predictor.predict(TransferFeatures(amount="1.00", sender_balance="1.00", recipient_balance="0.00"))
            if kafka.enabled:
                phase = "KAFKA_STARTUP_FAILED"
                state.worker = build_kafka_worker(kafka, predictor, configured)
                state.worker.start()
            state.predictor = predictor
        except FraudServiceError as failure:
            logger.error("Fraud service startup unavailable code=%s", failure.code.value)
        except Exception:
            logger.error("Fraud service startup unavailable code=%s", phase)
        try:
            yield
        finally:
            state.shutting_down = True
            if state.worker is not None:
                await asyncio.to_thread(state.worker.stop)
            state.worker = None
            state.predictor = None

    application = FastAPI(title="SecurePay fraud inference foundation", lifespan=lifespan,
                          docs_url=None, redoc_url=None, openapi_url=None, redirect_slashes=False)
    application.state.runtime = state

    @application.middleware("http")
    async def correlation(request,call_next):
        identifier=obs.correlation(request.headers.get("X-Correlation-ID")) or str(obs.uuid4())
        token=obs.CORRELATION.set(identifier)
        try:
            response=await call_next(request)
            response.headers["X-Correlation-ID"]=identifier
            return response
        finally:obs.CORRELATION.reset(token)

    if metrics_access.enabled:
        @application.get("/metrics",include_in_schema=False)
        def metrics(request: Request):
            if not metrics_access.authorized(request.headers.get("Authorization")):
                return Response(status_code=401,headers={"WWW-Authenticate":"Bearer","Cache-Control":"no-store"})
            obs.READY.set(int(state.ready))
            obs.KAFKA_READY.set(int(state.worker is not None and state.worker.ready))
            return Response(obs.generate_latest(obs.REGISTRY),headers={"Content-Type":"text/plain; version=0.0.4; charset=utf-8","Cache-Control":"no-store"})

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
