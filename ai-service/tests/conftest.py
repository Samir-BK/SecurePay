import hashlib
import json
from decimal import Decimal

import joblib
import numpy as np
import pandas as pd
import pytest
from sklearn.calibration import CalibratedClassifierCV
from sklearn.ensemble import RandomForestClassifier

from securepay_fraud.config import FEATURE_ORDER, Settings
from securepay_fraud.model_loader import LoadedModel


@pytest.fixture(scope="session")
def fitted_model():
    rng = np.random.default_rng(42)
    values = rng.uniform(0, 100, size=(100, 3))
    frame = pd.DataFrame(values, columns=FEATURE_ORDER)
    labels = (values[:, 0] > 50).astype(int)
    return CalibratedClassifierCV(
        RandomForestClassifier(n_estimators=5, random_state=42, n_jobs=1),
        method="isotonic", cv=2, ensemble=True,
    ).fit(frame, labels)


@pytest.fixture
def artifact(tmp_path, fitted_model):
    model_path = tmp_path / "model.joblib"
    joblib.dump(fitted_model, model_path)
    metadata_path = tmp_path / "metadata.json"
    metadata_path.write_text(json.dumps({
        "model_version": "1.0.0", "features": list(FEATURE_ORDER), "positive_class": 1,
        "threshold": 0.25, "algorithm": "Random Forest", "calibration": "isotonic",
        "sklearn_version": "1.10.0",
    }))
    return Settings(model_path=model_path, metadata_path=metadata_path,
                    expected_sha256=hashlib.sha256(model_path.read_bytes()).hexdigest(),
                    model_version="1.0.0")


class ProbabilityModel:
    def __init__(self, probabilities):
        self.probabilities = probabilities
        self.calls = 0
        self.frame = None

    def predict_proba(self, frame):
        self.calls += 1
        self.frame = frame
        if isinstance(self.probabilities, Exception):
            raise self.probabilities
        return self.probabilities

    def predict(self, frame):
        raise AssertionError("Class predictions must never be used")


@pytest.fixture
def bundle_factory():
    def create(probabilities=((0.75, 0.25),)):
        return LoadedModel(ProbabilityModel(probabilities), "1.0.0", "a" * 64,
                           FEATURE_ORDER, 1, Decimal("0.25"))
    return create


@pytest.fixture(autouse=True)
def disable_kafka_environment(monkeypatch):
    # Unit tests must not inherit an opt-in to a developer's real broker.
    monkeypatch.setenv("FRAUD_KAFKA_ENABLED", "false")
    monkeypatch.setenv("FRAUD_METRICS_ENABLED", "false")


@pytest.fixture
def risk_database(monkeypatch):
    """Dedicated disposable PostgreSQL; generated distinct admin/migrator/runtime credentials."""
    import docker
    import os
    import socket
    import subprocess
    import time
    from types import SimpleNamespace
    from uuid import uuid4
    import psycopg
    from psycopg import sql
    from app.storage.config import DatabaseSettings, MigrationCredentials
    from app.storage.migrate import migrate
    endpoint = os.environ.get('DOCKER_HOST') or subprocess.check_output(
        ['docker','context','inspect','--format','{{.Endpoints.docker.Host}}'],text=True).strip()
    client = docker.DockerClient(base_url=endpoint)
    container = None
    try:
        admin_password, migrator_password, runtime_password = uuid4().hex, uuid4().hex, uuid4().hex
        with socket.socket() as reservation:
            reservation.bind(('127.0.0.1',0))
            port=reservation.getsockname()[1]
        container=client.containers.run('postgres:17',detach=True,name='securepay-793-pg-'+uuid4().hex,
            environment={'POSTGRES_PASSWORD':admin_password,'POSTGRES_DB':'postgres'},
            ports={'5432/tcp':('127.0.0.1',port)},labels={'securepay.test.milestone':'7.9.3'})
        kwargs=dict(host='127.0.0.1',port=port,dbname='postgres',user='postgres',password=admin_password,connect_timeout=1)
        until=time.monotonic()+30
        while True:
            try:
                with psycopg.connect(**kwargs):pass
                break
            except psycopg.OperationalError:
                if time.monotonic()>=until:raise AssertionError('Disposable PostgreSQL did not start') from None
                time.sleep(0.1)
        with psycopg.connect(**kwargs,autocommit=True) as conn:
            for role,password in [('securepay_risk_migrator',migrator_password),('securepay_risk_app',runtime_password)]:
                conn.execute(sql.SQL('CREATE ROLE {} LOGIN PASSWORD {}').format(sql.Identifier(role),sql.Literal(password)))
            conn.execute('CREATE DATABASE securepay_risk_test OWNER securepay_risk_migrator')
        settings=DatabaseSettings(host='127.0.0.1',port=port,database='securepay_risk_test',user='securepay_risk_app',
            password=runtime_password,sslmode='disable',connect_timeout=1,statement_timeout_ms=3000,lock_timeout_ms=500)
        credentials=MigrationCredentials(user='securepay_risk_migrator',password=migrator_password)
        migrate(settings,credentials)
        for field in ['host','port','database','user','sslmode','connect_timeout','statement_timeout_ms','lock_timeout_ms']:
            monkeypatch.setenv('FRAUD_DB_'+field.upper(),str(getattr(settings,field)))
        monkeypatch.setenv('FRAUD_DB_PASSWORD',runtime_password)
        yield SimpleNamespace(settings=settings,credentials=credentials,container=container,admin=kwargs)
    finally:
        if container is not None:
            try:
                container.reload()
                if container.attrs['State'].get('Paused'):container.unpause()
            finally:container.remove(force=True,v=True)
        client.close()
