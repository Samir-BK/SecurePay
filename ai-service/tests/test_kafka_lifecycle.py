from fastapi.testclient import TestClient
from app.kafka.config import KafkaSettings
from securepay_fraud import main


class LifecycleWorker:
    def __init__(self):
        self.ready = False
        self.starts = 0
        self.stops = 0
    def start(self): self.starts += 1
    def stop(self):
        self.stops += 1
        self.ready = False
        return True


def test_disabled_transport_never_constructs_kafka_clients(artifact, monkeypatch):
    def forbidden(*args):
        raise AssertionError("Disabled Kafka must not construct clients")
    monkeypatch.setattr(main, "build_kafka_worker", forbidden)
    with TestClient(main.create_app(artifact, KafkaSettings())) as client:
        assert client.get("/ready").status_code == 200


def test_lifecycle_readiness_requires_both_model_and_worker_and_stops_once(artifact, monkeypatch):
    worker = LifecycleWorker()
    monkeypatch.setattr(main, "build_kafka_worker", lambda *args: worker)
    settings = KafkaSettings(enabled=True, bootstrap_servers="localhost:12345")
    app = main.create_app(artifact, settings)
    with TestClient(app) as client:
        assert worker.starts == 1
        assert client.get("/ready").status_code == 503
        assert client.get("/health").status_code == 200
        worker.ready = True
        assert client.get("/ready").status_code == 200
        worker.ready = False
        assert client.get("/ready").status_code == 503
        for path in ["/predict", "/docs", "/openapi.json"]:
            assert client.get(path).status_code == 404
    assert worker.stops == 1
    assert not app.state.runtime.ready


def test_invalid_kafka_configuration_never_loads_model_or_connects(artifact, monkeypatch, caplog):
    monkeypatch.setenv("FRAUD_KAFKA_ENABLED", "private-test-sentinel")
    monkeypatch.setattr(main, "load_trusted_model", lambda _: (_ for _ in ()).throw(AssertionError("Must not load")))
    with TestClient(main.create_app(artifact)) as client:
        assert client.get("/health").status_code == 200
        assert client.get("/ready").status_code == 503
    assert "CONFIGURATION_INVALID" in caplog.text
    assert "private-test-sentinel" not in caplog.text


def test_model_readiness_does_not_block_behind_inflight_inference(bundle_factory, monkeypatch):
    from concurrent.futures import ThreadPoolExecutor
    from threading import Event
    from securepay_fraud.predictor import Predictor
    bundle = bundle_factory()
    entered, release = Event(), Event()
    def blocked(frame):
        entered.set()
        assert release.wait(3)
        return [[0.9, 0.1]]
    monkeypatch.setattr(bundle.estimator, "predict_proba", blocked)
    predictor = Predictor(bundle)
    with ThreadPoolExecutor(max_workers=2) as pool:
        inference = pool.submit(predictor.predict, {"amount": "1.00", "sender_balance": "1.00", "recipient_balance": "0.00"})
        assert entered.wait(1)
        ready = pool.submit(lambda: predictor.ready)
        try:
            assert ready.result(timeout=0.2)
        finally:
            release.set()
            inference.result(timeout=2)


def test_enabled_kafka_without_risk_credentials_is_live_but_unready(artifact,monkeypatch):
    import os
    for name in list(os.environ):
        if name.startswith('FRAUD_DB_'):monkeypatch.delenv(name)
    settings=KafkaSettings(enabled=True,bootstrap_servers='127.0.0.1:1')
    with TestClient(main.create_app(artifact,settings)) as client:
        assert client.get('/health').status_code==200
        assert client.get('/ready').status_code==503
