import json
import logging
from uuid import uuid4
import pytest
from fastapi.testclient import TestClient
from app import observability as obs
from securepay_fraud.main import create_app
from securepay_fraud.predictor import Predictor


def access(monkeypatch,tmp_path):
    import secrets
    token=secrets.token_urlsafe(32);path=tmp_path/"scrape-token";path.write_text(token)
    monkeypatch.setenv("FRAUD_METRICS_ENABLED","true");monkeypatch.setenv("METRICS_SCRAPE_TOKEN_FILE",str(path))
    return token


def test_protected_metrics_no_sensitive_values(artifact,monkeypatch,tmp_path):
    token=access(monkeypatch,tmp_path);identifier=str(uuid4())
    with TestClient(create_app(artifact)) as client:
        assert client.get('/metrics').status_code==401
        assert client.get('/metrics',headers={'Authorization':'Bearer wrong'}).status_code==401
        response=client.get('/metrics',headers={'Authorization':'Bearer '+token,'X-Correlation-ID':identifier})
        assert response.status_code==200
        assert response.headers['X-Correlation-ID']==identifier
        assert 'securepay_fraud_inference_total' in response.text and 'securepay_fraud_ready 1.0' in response.text
        for value in (token,identifier,artifact.expected_sha256,'sender_balance','recipient_balance','model_version','risk_score'):
            assert value not in response.text
        assert client.post('/metrics',headers={'Authorization':'Bearer '+token}).status_code==405
        assert client.get('/predict').status_code==404
    assert obs.CORRELATION.get() is None


def test_metrics_disabled_by_default(artifact):
    with TestClient(create_app(artifact)) as client:assert client.get('/metrics').status_code==404


def test_missing_or_invalid_scrape_secret_fails_closed(monkeypatch,tmp_path):
    monkeypatch.setenv('FRAUD_METRICS_ENABLED','true');monkeypatch.setenv('METRICS_SCRAPE_TOKEN_FILE',str(tmp_path/'missing'))
    with pytest.raises(ValueError,match='Monitoring credential file is invalid'):create_app()


def test_record_metrics_only_mark_confirmed_commits_and_restore_context():
    outer=obs.CORRELATION.set(str(uuid4()));previous=obs.CORRELATION.get()
    try:
        before=obs.REGISTRY.get_sample_value('securepay_fraud_kafka_records_total',{'outcome':'interrupted'}) or 0
        with obs.record_span(str(uuid4()).encode()):pass
        assert obs.REGISTRY.get_sample_value('securepay_fraud_kafka_records_total',{'outcome':'interrupted'})==before+1
        assert obs.CORRELATION.get()==previous
        with pytest.raises(RuntimeError):
            with obs.record_span(str(uuid4()).encode()):raise RuntimeError('private body')
        assert obs.CORRELATION.get()==previous
    finally:obs.CORRELATION.reset(outer)


def test_safe_json_drops_secrets_messages_stacktraces_and_invalid_correlation():
    formatter=obs.SafeJsonFormatter()
    record=logging.LogRecord('third.party',logging.ERROR,'private',1,'password=%s',('do-not-expose',),None)
    result=formatter.format(record)
    assert 'do-not-expose' not in result and 'password' not in result and 'private' not in result
    assert json.loads(result)['code']=='APPLICATION_LOG'
    assert obs.correlation(b'customer@example.com') is None


def test_inference_outcomes_and_latency_are_measured_without_input_labels(bundle_factory):
    model=Predictor(bundle_factory(((0.9,0.1),)))
    before=obs.REGISTRY.get_sample_value('securepay_fraud_inference_total',{'outcome':'low_risk'}) or 0
    model.predict({'amount':'1','sender_balance':'2','recipient_balance':'0'})
    assert obs.REGISTRY.get_sample_value('securepay_fraud_inference_total',{'outcome':'low_risk'})==before+1
    assert obs.REGISTRY.get_sample_value('securepay_fraud_inference_seconds_count')>0
