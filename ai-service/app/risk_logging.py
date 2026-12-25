"""JSON-message structured events with an explicit safe-field allowlist."""
import json
import logging

ALLOWED = {"phase", "attempt", "max_attempts", "delay_seconds", "kind", "action"}
logger = logging.getLogger("securepay.risk")


def event(level, code, **fields):
    if not set(fields).issubset(ALLOWED):
        raise ValueError("Unsafe log field")
    from app.observability import RECOVERY
    phase=fields.get("phase","worker")
    if phase not in {"storage","publication","offset","connection","worker"}:phase="worker"
    RECOVERY.labels(phase,"confirmed" if str(code)=="DELIVERY_CONFIRMED" else "failure" if level>=logging.ERROR else "retry").inc()
    logger.log(level, json.dumps({"service": "securepay-risk", "code": str(code), **fields}, sort_keys=True, separators=(',', ':')))
