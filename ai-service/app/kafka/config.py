"""Explicit, bounded Kafka configuration; financial admission is a separate backend control."""
import logging
import os
from typing import Literal
from pydantic import BaseModel, ConfigDict, Field, SecretStr, field_validator, model_validator
from .errors import KafkaFailure, KafkaFailureCode

REQUEST_TOPIC = "securepay.payment-requests.v1"
ASSESSMENT_TOPIC = "securepay.fraud-assessments.v1"


class KafkaSettings(BaseModel):
    model_config = ConfigDict(frozen=True, extra="forbid", hide_input_in_errors=True)
    enabled: bool = False
    bootstrap_servers: str | None = Field(default=None, repr=False)
    group_id: str = Field(default="securepay-fraud-assessor-v2", min_length=1, max_length=128, pattern=r"^[A-Za-z0-9._-]+$")
    client_id: str = Field(default="securepay-fraud-assessor", min_length=1, max_length=128, pattern=r"^[A-Za-z0-9._-]+$")
    security_protocol: Literal["PLAINTEXT", "SSL", "SASL_SSL"] = "PLAINTEXT"
    ssl_ca_location: str | None = Field(default=None, repr=False)
    sasl_mechanism: Literal["PLAIN", "SCRAM-SHA-256", "SCRAM-SHA-512"] = "SCRAM-SHA-512"
    sasl_username: SecretStr | None = Field(default=None, repr=False)
    sasl_password: SecretStr | None = Field(default=None, repr=False)
    metadata_timeout_seconds: float = Field(default=3, ge=0.1, le=10, allow_inf_nan=False)
    metadata_interval_seconds: float = Field(default=5, ge=0.1, le=30, allow_inf_nan=False)
    delivery_timeout_seconds: float = Field(default=10, ge=1, le=30, allow_inf_nan=False)
    processing_timeout_seconds: float = Field(default=120, ge=2, le=180, allow_inf_nan=False)
    shutdown_timeout_seconds: float = Field(default=30, ge=3, le=90, allow_inf_nan=False)
    poll_timeout_seconds: float = Field(default=0.25, ge=0.05, le=1, allow_inf_nan=False)

    evaluation_max_attempts: int = Field(default=3, ge=1, le=5)
    publication_max_attempts: int = Field(default=3, ge=1, le=5)
    infrastructure_max_attempts: int = Field(default=3, ge=1, le=5)
    retry_base_seconds: float = Field(default=0.5, ge=0.01, le=5, allow_inf_nan=False)
    retry_max_seconds: float = Field(default=5, ge=0.01, le=30, allow_inf_nan=False)
    evaluation_lease_seconds: float = Field(default=60, ge=0.1, le=180, allow_inf_nan=False)
    publication_lease_seconds: float = Field(default=60, ge=2, le=180, allow_inf_nan=False)

    @field_validator("enabled", mode="before")
    @classmethod
    def explicit_boolean(cls, value):
        if type(value) is bool:
            return value
        if value in ("true", "false"):
            return value == "true"
        raise ValueError("Explicit true/false required")

    @model_validator(mode="after")
    def safe_configuration(self):
        if self.enabled and (not self.bootstrap_servers or not self.bootstrap_servers.strip()):
            raise ValueError("Enabled Kafka requires explicit bootstrap servers")
        if self.bootstrap_servers and any(c.isspace() for c in self.bootstrap_servers):
            raise ValueError("Invalid bootstrap server list")
        if self.security_protocol == "SASL_SSL":
            if not self.sasl_username or not self.sasl_password:
                raise ValueError("SASL credentials required")
        elif self.sasl_username or self.sasl_password:
            raise ValueError("Credentials require SASL_SSL")
        if self.processing_timeout_seconds <= self.delivery_timeout_seconds + 1:
            raise ValueError("Processing budget must exceed delivery timeout")
        if self.shutdown_timeout_seconds <= self.delivery_timeout_seconds + self.metadata_timeout_seconds + 2:
            raise ValueError("Shutdown budget must allow bounded delivery and metadata calls")
        if self.retry_max_seconds < self.retry_base_seconds:
            raise ValueError("Invalid retry backoff bounds")
        if self.publication_lease_seconds <= self.delivery_timeout_seconds + 1:
            raise ValueError("Publication lease must exceed delivery timeout")
        return self

    @classmethod
    def from_environment(cls):
        prefix = "FRAUD_KAFKA_"
        return cls.model_validate({name: os.environ[prefix + name.upper()]
                                   for name in cls.model_fields if prefix + name.upper() in os.environ})

    def common_config(self):
        config = {"bootstrap.servers": self.bootstrap_servers, "client.id": self.client_id,
                  "security.protocol": self.security_protocol, "allow.auto.create.topics": False,
                  "socket.timeout.ms": 5000}
        if self.ssl_ca_location:
            config["ssl.ca.location"] = self.ssl_ca_location
        if self.security_protocol == "SASL_SSL":
            config.update({"sasl.mechanism": self.sasl_mechanism,
                           "sasl.username": self.sasl_username.get_secret_value(),
                           "sasl.password": self.sasl_password.get_secret_value()})
        return config

    def consumer_config(self):
        return {**self.common_config(), "group.id": self.group_id,
                "enable.auto.commit": False, "enable.auto.offset.store": False,
                "auto.offset.reset": "error", "isolation.level": "read_committed",
                "enable.partition.eof": False, "group.protocol": "classic",
                "partition.assignment.strategy": "range", "max.poll.interval.ms": 300000,
                "session.timeout.ms": 10000, "heartbeat.interval.ms": 3000,
                "fetch.message.max.bytes": 131072, "queued.max.messages.kbytes": 256}

    def producer_config(self):
        return {**self.common_config(), "enable.idempotence": True, "acks": "all",
                "max.in.flight.requests.per.connection": 1, "delivery.report.only.error": False,
                "message.send.max.retries": 2147483647,
                "delivery.timeout.ms": int(self.delivery_timeout_seconds * 1000),
                "request.timeout.ms": min(5000, int(self.delivery_timeout_seconds * 1000)),
                "linger.ms": 0, "message.max.bytes": 131072,
                "queue.buffering.max.messages": 10, "queue.buffering.max.kbytes": 256}


class SanitizedKafkaLogger:
    """librdkafka diagnostics may contain hosts or authentication details; retain fixed codes."""
    def log(self, level, message, *args, **kwargs):
        logging.getLogger("securepay.kafka.client").log(level, "Kafka client diagnostic code=KAFKA_CLIENT")


def require_topic(metadata, topic):
    entry = metadata.topics.get(topic)
    if entry is None or entry.error is not None or not entry.partitions:
        raise KafkaFailure(KafkaFailureCode.CONNECTION_FAILED)
    if any(partition.error is not None for partition in entry.partitions.values()):
        raise KafkaFailure(KafkaFailureCode.CONNECTION_FAILED)
