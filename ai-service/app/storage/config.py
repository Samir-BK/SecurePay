import os
from typing import Literal
from pydantic import BaseModel, ConfigDict, Field, SecretStr


class DatabaseSettings(BaseModel):
    model_config = ConfigDict(frozen=True, extra="forbid", hide_input_in_errors=True)
    host: str = Field(min_length=1, repr=False)
    port: int = Field(default=5432, ge=1, le=65535)
    database: str = Field(pattern=r"^securepay_risk[a-zA-Z0-9_]*$", repr=False)
    user: str = Field(pattern=r"^securepay_risk_app[a-zA-Z0-9_]*$", repr=False)
    password: SecretStr = Field(min_length=1, repr=False)
    sslmode: Literal["disable", "require", "verify-ca", "verify-full"] = "verify-full"
    sslrootcert: str | None = Field(default=None, repr=False)
    connect_timeout: int = Field(default=3, ge=1, le=10)
    statement_timeout_ms: int = Field(default=5000, ge=100, le=10000)
    lock_timeout_ms: int = Field(default=1000, ge=50, le=5000)

    @classmethod
    def from_environment(cls):
        return cls.model_validate({name: os.environ["FRAUD_DB_" + name.upper()]
                                   for name in cls.model_fields if "FRAUD_DB_" + name.upper() in os.environ})

    def connection_kwargs(self, *, migration_user=None, migration_password=None):
        values = {"host": self.host, "port": self.port, "dbname": self.database,
                  "user": migration_user or self.user,
                  "password": migration_password or self.password.get_secret_value(),
                  "sslmode": self.sslmode, "connect_timeout": self.connect_timeout,
                  "application_name": "securepay-risk",
                  "options": f"-c search_path=pg_catalog -c statement_timeout={self.statement_timeout_ms} "
                             f"-c lock_timeout={self.lock_timeout_ms} -c idle_in_transaction_session_timeout=60000"}
        if self.sslrootcert:
            values["sslrootcert"] = self.sslrootcert
        return values


class MigrationCredentials(BaseModel):
    model_config = ConfigDict(frozen=True, extra="forbid", hide_input_in_errors=True)
    user: str = Field(pattern=r"^securepay_risk_migrator[a-zA-Z0-9_]*$", repr=False)
    password: SecretStr = Field(min_length=1, repr=False)

    @classmethod
    def from_environment(cls):
        return cls(user=os.environ["FRAUD_DB_MIGRATION_USER"], password=os.environ["FRAUD_DB_MIGRATION_PASSWORD"])
