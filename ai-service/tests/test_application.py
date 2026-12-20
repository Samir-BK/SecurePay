from fastapi.testclient import TestClient
import pytest

from securepay_fraud import main
from securepay_fraud.errors import FraudServiceError
from securepay_fraud.main import create_app


def test_startup_once_and_health_only_routes(artifact, monkeypatch):
    real_load = main.load_trusted_model
    calls = []
    def load(settings):
        calls.append(settings)
        return real_load(settings)
    monkeypatch.setattr(main, "load_trusted_model", load)
    app = create_app(artifact)
    assert not app.state.runtime.ready
    with TestClient(app) as client:
        for _ in range(3):
            assert client.get("/health").json() == {"status": "UP"}
            assert client.get("/ready").json() == {"status": "READY"}
        for path in ["/predict", "/prediction", "/docs", "/redoc", "/openapi.json"]:
            assert client.get(path).status_code == 404
            assert client.post(path, json={"amount": 1}).status_code == 404
        assert {route.path for route in app.routes} == {"/health", "/ready"}
        assert len(calls) == 1
    assert not app.state.runtime.ready


def test_bad_configuration_is_live_not_ready(monkeypatch, caplog):
    def invalid():
        raise ValueError("private/path secret")
    monkeypatch.setattr(main.Settings, "from_environment", invalid)
    with TestClient(create_app()) as client:
        assert client.get("/health").status_code == 200
        response = client.get("/ready")
        assert response.status_code == 503
        assert response.json() == {"status": "NOT_READY"}
    assert "private/path" not in caplog.text
    assert "secret" not in caplog.text


def test_tampered_model_cannot_be_ready(artifact, caplog):
    artifact.model_path.write_bytes(b"private/path secret")
    with TestClient(create_app(artifact)) as client:
        assert client.get("/health").status_code == 200
        assert client.get("/ready").status_code == 503
    assert "private/path" not in caplog.text
    assert "secret" not in caplog.text


def test_warmup_failure_and_runtime_failure_degrade_readiness(artifact, bundle_factory, monkeypatch):
    broken = bundle_factory(RuntimeError("secret"))
    monkeypatch.setattr(main, "load_trusted_model", lambda _: broken)
    with TestClient(create_app(artifact)) as client:
        assert client.get("/ready").status_code == 503
    bundle = bundle_factory()
    monkeypatch.setattr(main, "load_trusted_model", lambda _: bundle)
    app = create_app(artifact)
    with TestClient(app) as client:
        assert client.get("/ready").status_code == 200
        bundle.estimator.probabilities = RuntimeError("secret")
        with pytest.raises(FraudServiceError):
            app.state.runtime.predictor.predict({"amount": 1, "sender_balance": 1, "recipient_balance": 0})
        assert client.get("/health").status_code == 200
        assert client.get("/ready").status_code == 503
