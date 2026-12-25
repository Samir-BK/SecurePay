"""Bounded process metrics and allowlisted JSON logs; never money, identities or payloads."""
from contextlib import contextmanager
from contextvars import ContextVar
from datetime import datetime, timezone
import hmac
import json
import logging
import os
from pathlib import Path
import re
from time import perf_counter
from uuid import UUID, uuid4
from prometheus_client import CollectorRegistry, Counter, Gauge, Histogram, ProcessCollector, GCCollector, generate_latest

from securepay_fraud.errors import FailureCode
from app.kafka.errors import KafkaFailureCode
SAFE_CODES={x.value for x in FailureCode}|{x.value for x in KafkaFailureCode}|{"DELIVERY_CONFIRMED","COMMIT_FAILED","RECORD_FINISHED"}

REGISTRY = CollectorRegistry()
ProcessCollector(registry=REGISTRY)
GCCollector(registry=REGISTRY)
INFERENCE = Counter("securepay_fraud_inference", "Inference attempts, including startup warmup", ["outcome"], registry=REGISTRY)
INFERENCE_SECONDS = Histogram("securepay_fraud_inference_seconds", "Inference attempt latency", registry=REGISTRY)
RECORDS = Counter("securepay_fraud_kafka_records", "Kafka record dispositions; acknowledged only after exact offset commit", ["outcome"], registry=REGISTRY)
RECORD_SECONDS = Histogram("securepay_fraud_kafka_processing_seconds", "Record processing latency including retries", registry=REGISTRY)
RECOVERY = Counter("securepay_fraud_recovery_events", "Bounded recovery observations, not durable retry budgets", ["phase", "outcome"], registry=REGISTRY)
READY = Gauge("securepay_fraud_ready", "Trusted model and required worker are ready", registry=REGISTRY)
KAFKA_READY = Gauge("securepay_fraud_kafka_ready", "Required Kafka worker ready (zero when disabled)", registry=REGISTRY)
CORRELATION = ContextVar("correlation_id", default=None)
UUID_PATTERN = re.compile(r"[0-9a-fA-F]{8}(-[0-9a-fA-F]{4}){3}-[0-9a-fA-F]{12}")


def correlation(value):
    try:
        if isinstance(value, bytes): value=value.decode("ascii")
        return str(UUID(value)) if isinstance(value,str) and UUID_PATTERN.fullmatch(value) else None
    except (ValueError,UnicodeError): return None


@contextmanager
def record_span(key):
    token=CORRELATION.set(correlation(key));start=perf_counter();state={"outcome":"interrupted"}
    try: yield state
    except Exception as failure:
        state["outcome"]="dead_lettered" if getattr(getattr(failure,"code",None),"value",None)=="DEAD_LETTERED" else "failed"
        raise
    finally:
        outcome=state["outcome"]
        RECORDS.labels(outcome).inc();RECORD_SECONDS.observe(perf_counter()-start)
        logging.getLogger("securepay.risk").info(json.dumps({"code":"RECORD_FINISHED","phase":"worker","kind":outcome}))
        CORRELATION.reset(token)


class MetricsAccess:
    def __init__(self):
        enabled=os.environ.get("FRAUD_METRICS_ENABLED","false").lower()
        if enabled not in {"true","false"}: raise ValueError("Invalid monitoring configuration")
        self.enabled=enabled=="true";self._header=None
        if self.enabled:
            try:
                path=Path(os.environ["METRICS_SCRAPE_TOKEN_FILE"])
                if path.stat().st_size>128:raise ValueError()
                token=path.read_text().strip()
                if not re.fullmatch(r"[A-Za-z0-9_-]{43,86}",token):raise ValueError()
                self._header="Bearer "+token
            except Exception:raise ValueError("Monitoring credential file is invalid") from None
    def authorized(self,value):
        return isinstance(value,str) and len(value)<=128 and self._header is not None and hmac.compare_digest(self._header.encode(),value.encode())


class SafeJsonFormatter(logging.Formatter):
    def format(self, record):
        data={"timestamp":datetime.now(timezone.utc).isoformat(),"level":record.levelname,"service":"securepay-fraud","code":"APPLICATION_LOG"}
        try:
            message=record.getMessage()
            if record.name=="securepay.risk" and message.startswith("{"):
                fields=json.loads(message)
                if fields.get("code") in SAFE_CODES:data["code"]=fields["code"]
                for name in ("phase","kind","action"):
                    value=fields.get(name)
                    if isinstance(value,str) and re.fullmatch(r"[a-z_/-]{1,32}",value):data[name]=value
                for name in ("attempt","max_attempts","delay_seconds"):
                    value=fields.get(name)
                    if isinstance(value,(int,float)) and not isinstance(value,bool) and 0<=value<=10000:data[name]=value
            else:
                code=re.search(r"code=([A-Z_]{1,64})",message)
                if code and code.group(1) in SAFE_CODES:data["code"]=code.group(1)
                if message in {"Application startup complete.","Application shutdown complete.","Waiting for application startup.","Waiting for application shutdown.","Shutting down"}:data["message"]=message
        except Exception:pass
        if CORRELATION.get():data["correlation_id"]=CORRELATION.get()
        return json.dumps(data,separators=(",",":"),allow_nan=False)
