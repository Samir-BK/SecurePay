"""Risk-only PostgreSQL transaction/crash/immutability tests; no financial database exists here."""
from concurrent.futures import ThreadPoolExecutor
from datetime import datetime, timedelta, timezone
import hashlib
import json
import os
from pathlib import Path
import subprocess
import sys
from threading import Lock
from time import sleep
from types import SimpleNamespace
from uuid import uuid4, UUID
import psycopg
import pytest
from app.kafka.config import KafkaSettings, REQUEST_TOPIC
from app.kafka.dead_letter import DeadLetterEvent
from app.kafka.errors import KafkaFailure, KafkaFailureCode
from app.kafka.processor import AssessmentProcessor
from app.kafka.retry import RetryPolicy
from app.storage.migrate import migrate
from app.storage.store import RiskStore, Pending, StorageFailure
from app.storage.intervene import intervene
from securepay_fraud.model_loader import load_trusted_model
from securepay_fraud.predictor import Predictor
from test_kafka_integration import fresh_request, until

pytestmark=pytest.mark.integration


def components(risk_database,artifact,**settings):
    config=KafkaSettings(enabled=True,bootstrap_servers='127.0.0.1:1',delivery_timeout_seconds=1,
        retry_base_seconds=0.01,retry_max_seconds=0.02,evaluation_lease_seconds=2,publication_lease_seconds=3,**settings)
    store=RiskStore(risk_database.settings,config,RetryPolicy(0.01,0.02))
    processor=AssessmentProcessor(Predictor(load_trusted_model(artifact)),artifact)
    return store,processor


def prepare(store,processor,request,offset=0):
    body=request if isinstance(request,bytes) else json.dumps(request).encode()
    key=json.loads(body)['paymentId'].encode()
    return store.prepare(REQUEST_TOPIC,0,offset,key,body,processor)


def rows(database,query,*parameters):
    with psycopg.connect(**database.settings.connection_kwargs()) as conn:
        return conn.execute(query,parameters).fetchall()


def management(database,query,*parameters):
    with psycopg.connect(**database.settings.connection_kwargs(migration_user=database.credentials.user,
                         migration_password=database.credentials.password.get_secret_value())) as conn:
        return conn.execute(query,parameters).fetchall() if query.lstrip().upper().startswith('SELECT') else conn.execute(query,parameters)


def test_first_result_is_atomic_and_reused_after_upgrade_and_expiry(risk_database,artifact):
    store,processor=components(risk_database,artifact)
    request=fresh_request(artifact)
    first=prepare(store,processor,request)
    assert len(rows(risk_database,'SELECT * FROM risk.assessments'))==1
    assert len(rows(risk_database,'SELECT * FROM risk.outbox'))==1
    class NewModel:
        predictor=SimpleNamespace(ready=True)
        def process(self,*args):raise AssertionError('Persisted assessment must never be reevaluated')
    # The current clock/model is irrelevant to a committed immutable verdict.
    processor.clock=lambda: datetime.now(timezone.utc)+timedelta(days=365)
    again=prepare(RiskStore(risk_database.settings,store.kafka,store.retry),NewModel(),request,99)
    assert again.value==first.value
    assert again.id==first.id
    assert rows(risk_database,'SELECT attempts FROM risk.requests')==[(1,)]


def test_concurrent_processors_persist_exactly_one_first_decision(risk_database,artifact,monkeypatch):
    store,processor=components(risk_database,artifact)
    request=fresh_request(artifact)
    calls=[]
    original=processor.process
    lock=Lock()
    def counted(*args):
        with lock:calls.append(1)
        sleep(1.7)  # longer than a database lock timeout; a duplicate must wait, not rescore
        return original(*args)
    monkeypatch.setattr(processor,'process',counted)
    def process():
        for _ in range(100):
            value=prepare(store,processor,request)
            if not isinstance(value,Pending):return value
            sleep(0.01)
        raise AssertionError('Concurrent evaluation did not settle')
    with ThreadPoolExecutor(max_workers=2) as pool:
        one,two=list(pool.map(lambda _:process(),range(2)))
    assert one.value==two.value
    assert len(calls)==1
    assert rows(risk_database,'SELECT count(*) FROM risk.assessments')==[(1,)]


@pytest.mark.parametrize('variant',['CHANGED_BODY','CHANGED_KEY','SECOND_REQUEST_FOR_ASSESSMENT'])
def test_conflicts_cannot_replace_the_original_result(risk_database,artifact,variant):
    store,processor=components(risk_database,artifact)
    request=fresh_request(artifact)
    first=prepare(store,processor,request)
    request_id=UUID(request['eventId'])
    if variant=='CHANGED_BODY':request['payload']['senderBalance']='999.00'
    elif variant=='SECOND_REQUEST_FOR_ASSESSMENT':request['eventId']=str(uuid4())
    key=(str(uuid4()) if variant=='CHANGED_KEY' else request['paymentId']).encode()
    diagnostic=store.prepare(REQUEST_TOPIC,0,1,key,json.dumps(request).encode(),processor)
    event=DeadLetterEvent.model_validate_json(diagnostic.value)
    assert event.reasonCode=='CONFLICTING_PAYLOAD'
    assert event.assessmentMayExist
    assert rows(risk_database,'SELECT result_bytes FROM risk.assessments')==[(first.value,)]
    assert rows(risk_database,'SELECT active_output FROM risk.requests WHERE request_id=%s',request_id)==[(first.id,)]
    assert rows(risk_database,'SELECT count(*) FROM risk.requests')==[(1,)]


def test_invalid_payload_is_never_saved_or_copied_to_dead_letter(risk_database,artifact,caplog):
    store,processor=components(risk_database,artifact)
    request=fresh_request(artifact)
    request['password']='private-test-password'
    body=json.dumps(request).encode()
    output=store.prepare(REQUEST_TOPIC,0,3,request['paymentId'].encode(),body,processor)
    assert b'private-test-password' not in output.value
    assert DeadLetterEvent.model_validate_json(output.value).bodySha256==hashlib.sha256(body).hexdigest()
    assert rows(risk_database,'SELECT count(*) FROM risk.requests')==[(0,)]
    assert rows(risk_database,'SELECT count(*) FROM risk.assessments')==[(0,)]
    assert 'private-test-password' not in caplog.text
    duplicate=store.prepare(REQUEST_TOPIC,0,4,request['paymentId'].encode(),body,processor)
    assert duplicate.value==output.value  # original persisted diagnostic timestamp/pointer retained


def test_crash_during_evaluation_reserves_attempt_and_releases_lock(risk_database,artifact):
    store,processor=components(risk_database,artifact)
    request=fresh_request(artifact)
    script='''
import json,os
from app.storage.config import DatabaseSettings
from app.storage.store import RiskStore
from app.kafka.config import KafkaSettings,REQUEST_TOPIC
from app.kafka.retry import RetryPolicy
class Crash:
    def process(self,*args):os._exit(91)
value=os.environ['RISK_TEST_REQUEST'].encode()
request=json.loads(value)
settings=KafkaSettings(enabled=True,bootstrap_servers='127.0.0.1:1',evaluation_lease_seconds=0.3)
RiskStore(DatabaseSettings.from_environment(),settings,RetryPolicy()).prepare(REQUEST_TOPIC,0,0,request['paymentId'].encode(),value,Crash())
'''
    child=subprocess.run([sys.executable,'-c',script],env={**os.environ,'RISK_TEST_REQUEST':json.dumps(request)},
                         capture_output=True,timeout=15)
    assert child.returncode==91
    assert rows(risk_database,'SELECT attempts FROM risk.requests')==[(1,)]
    assert rows(risk_database,'SELECT count(*) FROM risk.assessments')==[(0,)]
    until(lambda: rows(risk_database,'SELECT processing_until<=clock_timestamp() FROM risk.requests')==[(True,)])
    output=prepare(store,processor,request)
    assert not isinstance(output,Pending)
    assert rows(risk_database,'SELECT attempts FROM risk.requests')==[(2,)]
    assert rows(risk_database,'SELECT count(*) FROM risk.assessments')==[(1,)]


def test_fenced_publishers_cannot_confirm_with_an_expired_token(risk_database,artifact):
    store,processor=components(risk_database,artifact)
    output=prepare(store,processor,fresh_request(artifact))
    one=store.claim(output.id)
    management(risk_database,"UPDATE risk.outbox SET lease_until=clock_timestamp()-interval '1 second' WHERE id=%s",output.id)
    two=store.claim(output.id)
    assert one.token!=two.token
    with pytest.raises(KafkaFailure) as failure:store.confirm(one)
    assert failure.value.code==KafkaFailureCode.LEASE_LOST
    assert store.confirm(two)
    again=store.claim(output.id)
    assert again.done and again.value==output.value


def test_retry_budgets_survive_restart_and_require_idempotent_audited_grant(risk_database,artifact):
    store,processor=components(risk_database,artifact,publication_max_attempts=2)
    output=prepare(store,processor,fresh_request(artifact))
    one=store.claim(output.id)
    store.failed_delivery(one,KafkaFailure(KafkaFailureCode.PUBLICATION_FAILED))
    sleep(0.03)
    two=store.claim(output.id)
    with pytest.raises(KafkaFailure):store.failed_delivery(two,KafkaFailure(KafkaFailureCode.PUBLICATION_FAILED))
    restarted=RiskStore(risk_database.settings,store.kafka,store.retry)
    with pytest.raises(KafkaFailure) as held:restarted.claim(output.id)
    assert held.value.code==KafkaFailureCode.DELIVERY_HELD
    operation=uuid4()
    for _ in range(2):
        intervene(risk_database.settings,risk_database.credentials,operation,output.id,'RETRY_DELIVERY','test-operator','BROKER_REPAIRED',1)
    assert rows(risk_database,'SELECT attempts,max_attempts FROM risk.outbox')==[(2,3)]
    assert rows(risk_database,'SELECT count(*) FROM risk.interventions')==[(1,)]
    assert restarted.claim(output.id).attempts==3


def test_runtime_role_cannot_mutate_history_or_reset_budgets(risk_database,artifact):
    store,processor=components(risk_database,artifact)
    output=prepare(store,processor,fresh_request(artifact))
    for query in ["UPDATE risk.assessments SET outcome='REVIEW_REQUIRED'",'UPDATE risk.requests SET attempts=0',
                  'UPDATE risk.requests SET max_attempts=max_attempts+1',"UPDATE risk.outbox SET message_key='changed'",
                  'DELETE FROM risk.requests','TRUNCATE risk.outbox']:
        with pytest.raises(psycopg.Error):rows(risk_database,query)
    with pytest.raises(psycopg.Error):management(risk_database,'DELETE FROM risk.assessments')
    assert rows(risk_database,'SELECT count(*) FROM risk.assessments')==[(1,)]
    migrate(risk_database.settings,risk_database.credentials)  # repeatable checksum validation
    assert rows(risk_database,'SELECT count(*) FROM risk.schema_migrations')==[(1,)]


def test_first_invalid_identity_cannot_silently_become_a_new_payload(risk_database,artifact):
    store,processor=components(risk_database,artifact)
    request=fresh_request(artifact)
    request['unexpected']='private-test-sentinel'
    first=prepare(store,processor,request)
    assert DeadLetterEvent.model_validate_json(first.value).reasonCode=='INVALID_REQUEST'
    del request['unexpected']
    corrected=prepare(store,processor,request,1)
    assert DeadLetterEvent.model_validate_json(corrected.value).reasonCode=='CONFLICTING_PAYLOAD'
    assert rows(risk_database,'SELECT count(*) FROM risk.assessments')==[(0,)]


@pytest.mark.parametrize('variant',['VERDICT_EXISTS','EXPIRED','UNSUPPORTED'])
def test_intervention_cannot_replace_verdicts_extend_deadlines_or_bypass_eligibility(risk_database,artifact,variant):
    store,processor=components(risk_database,artifact)
    request=fresh_request(artifact,'90.00' if variant=='VERDICT_EXISTS' else '10.25')
    if variant=='EXPIRED':
        now=datetime.now(timezone.utc)
        request['occurredAt']=(now-timedelta(minutes=10)).isoformat().replace('+00:00','Z')
        request['payload']['assessmentDeadline']=(now-timedelta(minutes=5)).isoformat().replace('+00:00','Z')
    elif variant=='UNSUPPORTED':request['payload']['senderBalance']='0.00'
    output=prepare(store,processor,request)
    store.confirm(store.claim(output.id))  # store-level simulated delivery confirmation
    before=rows(risk_database,'SELECT state,attempts,max_attempts,deadline,active_output FROM risk.requests')
    with pytest.raises(ValueError):
        intervene(risk_database.settings,risk_database.credentials,uuid4(),UUID(request['eventId']),
                  'RESUME_EVALUATION','test-operator','MODEL_RESTORED',1)
    assert rows(risk_database,'SELECT state,attempts,max_attempts,deadline,active_output FROM risk.requests')==before
    assert rows(risk_database,'SELECT count(*) FROM risk.interventions')==[(0,)]


def test_risk_migrations_reject_changed_history_and_support_forward_upgrade(risk_database,artifact,tmp_path,monkeypatch):
    import app.storage.migrate as migrations
    store,processor=components(risk_database,artifact)
    output=prepare(store,processor,fresh_request(artifact))
    original=migrations.files()
    bad=tmp_path/original[0].name
    bad.write_text(original[0].read_text()+'\n')
    with monkeypatch.context() as patch:
        patch.setattr(migrations,'files',lambda:[bad])
        with pytest.raises(ValueError):migrate(risk_database.settings,risk_database.credentials)
        with pytest.raises(StorageFailure) as mismatch:store.check_connection()
        assert not mismatch.value.transient
    second=tmp_path/'V2__test_forward_upgrade.sql'
    second.write_text('CREATE INDEX risk_test_forward_index ON risk.requests(payment_id);\n')
    with monkeypatch.context() as patch:
        patch.setattr(migrations,'files',lambda:[*original,second])
        migrate(risk_database.settings,risk_database.credentials)
        migrate(risk_database.settings,risk_database.credentials)
        store.check_connection()
        assert prepare(store,processor,json.loads(rows(risk_database,'SELECT body FROM risk.requests')[0][0])).value==output.value
        assert rows(risk_database,'SELECT version FROM risk.schema_migrations ORDER BY version')==[(1,),(2,)]
    with pytest.raises(StorageFailure):store.check_connection()  # an older binary cannot use a newer schema
