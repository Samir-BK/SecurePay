"""JSON-message structured events with an explicit safe-field allowlist."""
import json
import logging

ALLOWED = {"phase", "attempt", "max_attempts", "delay_seconds", "kind", "action"}
logger = logging.getLogger("securepay.risk")


def event(level, code, **fields):
    if not set(fields).issubset(ALLOWED):
        raise ValueError("Unsafe log field")
    logger.log(level, json.dumps({"service": "securepay-risk", "code": str(code), **fields}, sort_keys=True, separators=(',', ':')))
