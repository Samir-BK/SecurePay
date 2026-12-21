from threading import Event
from time import monotonic
from types import SimpleNamespace
from uuid import uuid4
import logging
import json
import pytest
from pydantic import ValidationError
from app.kafka.config import KafkaSettings, ASSESSMENT_TOPIC, REQUEST_TOPIC
from app.kafka.dead_letter import diagnostic, safe_ids, DeadLetterEvent, DLQ_TOPIC
from app.kafka.errors import KafkaFailure, KafkaFailureCode
from app.kafka.retry import RetryPolicy
from app.recovery import RecoveryCoordinator
from app.risk_logging import event
from app.storage.config import DatabaseSettings, MigrationCredentials
from app.storage.store import Delivery, StorageFailure


@pytest.mark.parametrize('attempt,ceiling',[(1,0.5),(2,1.0),(3,2.0),(10,5.0),(100000,5.0)])
@pytest.mark.parametrize('random',[0.0,0.5,1.0])
def test_backoff_is_exponential_capped_and_jittered(attempt,ceiling,random):
    assert RetryPolicy(0.5,5,lambda:random).delay(attempt)==ceiling*random


@pytest.mark.parametrize('code,transient',[(KafkaFailureCode.MODEL_MISMATCH,False),
    (KafkaFailureCode.INVALID_REQUEST,False),(KafkaFailureCode.STORAGE_INTEGRITY,False),
    (KafkaFailureCode.STORAGE_UNAVAILABLE,True),(KafkaFailureCode.DELIVERY_UNCONFIRMED,True)])
def test_failure_classification_is_explicit(code,transient):
    assert KafkaFailure(code).transient==transient


@pytest.mark.parametrize('changes',[{'database':'securepay'},{'user':'postgres'}, {'password':''},
    {'port':0},{'connect_timeout':100},{'sslmode':'prefer'}])
def test_risk_configuration_cannot_silently_use_financial_defaults(changes):
    values=dict(host='localhost',database='securepay_risk_test',user='securepay_risk_app',password='private-test-password')
    values.update(changes)
    with pytest.raises(ValidationError) as failure:DatabaseSettings(**values)
    assert 'private-test-password' not in str(failure.value)


def test_database_and_management_credentials_remain_hidden_and_distinct():
    settings=DatabaseSettings(host='localhost',database='securepay_risk_test',user='securepay_risk_app',password='private-test-password')
    assert 'private-test-password' not in repr(settings)
    assert settings.connection_kwargs()['sslmode']=='verify-full'
    with pytest.raises(ValidationError):MigrationCredentials(user='securepay_risk_app',password='private-test-password')


@pytest.mark.parametrize('body',[b'\xff',None,b'{"password":"private-test-password"}',b'x'*65537])
def test_diagnostic_never_copies_invalid_body_key_or_exception_details(body):
    identity,key,data=diagnostic(REQUEST_TOPIC,0,9,b'private-key',body,'INVALID_REQUEST')
    duplicate=diagnostic(REQUEST_TOPIC,0,9,b'private-key',body,'INVALID_REQUEST')
    parsed=DeadLetterEvent.model_validate_json(data)
    assert identity==duplicate[0]
    assert key==str(identity)
    assert parsed.sourceOffset=='9'
    assert b'private-test-password' not in data
    assert b'private-key' not in data
    assert parsed.reasonCode=='INVALID_REQUEST'


def test_valid_untrusted_event_pointer_survives_other_malformed_ids():
    identity=uuid4()
    body=json.dumps({'eventId':str(identity),'paymentId':'invalid','payload':{}}).encode()
    assert safe_ids(body)==(identity,None,None)


def test_json_logs_have_safe_bounded_fields_only(caplog):
    event(logging.WARNING,'RETRY_WAIT',phase='storage',attempt=2,delay_seconds=0.1)
    record=next(record for record in caplog.records if record.name=='securepay.risk')
    data=json.loads(record.message)
    assert data['attempt']==2 and data['phase']=='storage'
    with pytest.raises(ValueError):event(logging.ERROR,'ERROR',password='private-test-password')
    assert 'private-test-password' not in caplog.text


class Store:
    def __init__(self):
        self.out=Delivery(uuid4(),'key',b'result',ASSESSMENT_TOPIC,False)
        self.claimed=0
        self.confirmed=0
        self.failed=0
        self.checked=0
        self.db_failures=0
    def check_connection(self):
        self.checked+=1
        if self.checked<=self.db_failures:raise StorageFailure()
    def prepare(self,*args):return self.out
    def claim(self,identity):
        self.claimed+=1
        if self.out.done:return self.out
        return Delivery(self.out.id,self.out.key,self.out.value,self.out.topic,False,uuid4(),self.claimed)
    def confirm(self,claimed):self.confirmed+=1
    def failed_delivery(self,claimed,failure):
        self.failed+=1
        return SimpleNamespace(delay=0.0)


class Publisher:
    def __init__(self,failures=0):self.calls=[];self.failures=failures
    def publish(self,prepared,stop,deadline):
        self.calls.append(prepared)
        if len(self.calls)<=self.failures:raise KafkaFailure(KafkaFailureCode.PUBLICATION_FAILED)


def recovery(store):
    settings=KafkaSettings(infrastructure_max_attempts=3,retry_base_seconds=0.01,retry_max_seconds=0.02)
    processor=SimpleNamespace(predictor=SimpleNamespace(ready=True))
    return RecoveryCoordinator(store,processor,settings,RetryPolicy(0.01,0.02,lambda:0))


def test_transient_database_retries_are_bounded_and_do_not_ack():
    store=Store();store.db_failures=10
    coordinator=recovery(store)
    with pytest.raises(StorageFailure):coordinator.check_connection(Event(),monotonic()+2)
    assert store.checked==3
    assert store.confirmed==0
    assert not coordinator.ready


def test_transient_database_recovery_then_confirmed_publication():
    store=Store();store.db_failures=1
    coordinator=recovery(store)
    coordinator.check_connection(Event(),monotonic()+2)
    publisher=Publisher(failures=1)
    coordinator.handle(REQUEST_TOPIC,0,0,b'key',b'value',publisher,Event(),monotonic()+2)
    assert store.checked==2
    assert store.failed==1
    assert store.confirmed==1
    assert publisher.calls[0].value==publisher.calls[1].value==b'result'


def test_persisted_delivery_confirmation_does_not_rescore_or_republish():
    store=Store()
    store.out=Delivery(store.out.id,'key',b'original',ASSESSMENT_TOPIC,True)
    publisher=Publisher()
    coordinator=recovery(store)
    coordinator.handle(REQUEST_TOPIC,0,0,b'key',b'value',publisher,Event(),monotonic()+2)
    assert publisher.calls==[]
    assert store.confirmed==0


def test_permanent_delivery_hold_never_becomes_a_dead_letter_or_ack():
    store=Store()
    def held(*args):raise KafkaFailure(KafkaFailureCode.DELIVERY_HELD,transient=False)
    store.failed_delivery=held
    publisher=Publisher(failures=10)
    coordinator=recovery(store)
    with pytest.raises(KafkaFailure) as failure:
        coordinator.handle(REQUEST_TOPIC,0,0,b'key',b'value',publisher,Event(),monotonic()+2)
    assert failure.value.code==KafkaFailureCode.DELIVERY_HELD
    assert store.confirmed==0
    assert all(call.topic==ASSESSMENT_TOPIC for call in publisher.calls)


def test_confirmed_dead_letter_is_reported_for_halt_after_exact_input_commit():
    store=Store();store.out=Delivery(store.out.id,'key',b'diagnostic',DLQ_TOPIC,False)
    publisher=Publisher()
    assert recovery(store).handle(REQUEST_TOPIC,0,0,b'key',b'value',publisher,Event(),monotonic()+2)
    assert store.confirmed==1
    assert publisher.calls[0].topic==DLQ_TOPIC


def test_stop_and_deadline_expiry_never_claim_or_publish():
    store=Store();coordinator=recovery(store);publisher=Publisher()
    stop=Event();stop.set()
    with pytest.raises(KafkaFailure):coordinator.handle(REQUEST_TOPIC,0,0,b'key',b'value',publisher,stop,monotonic()+2)
    with pytest.raises(KafkaFailure):coordinator.handle(REQUEST_TOPIC,0,0,b'key',b'value',publisher,Event(),monotonic()-1)
    assert store.claimed==0 and publisher.calls==[]


def test_readiness_does_not_turn_healthy_during_a_known_publication_retry():
    store=Store();coordinator=recovery(store)
    observed=[]
    class Inspecting(Publisher):
        def publish(self,*args):
            observed.append(coordinator.ready)
            return super().publish(*args)
    publisher=Inspecting(failures=1)
    coordinator.handle(REQUEST_TOPIC,0,0,b'key',b'value',publisher,Event(),monotonic()+2)
    assert observed==[True,False]
    assert coordinator.ready


def test_worker_does_not_multiply_exhausted_storage_retry_budgets():
    from app.kafka.consumer import KafkaWorker
    from test_kafka_worker import FakeConsumer, FakePublisher, until
    trace=[];consumer=FakeConsumer([],trace)
    store=Store();store.db_failures=10
    coordinator=recovery(store)
    worker=KafkaWorker(KafkaSettings(enabled=True,bootstrap_servers='localhost:1',retry_base_seconds=0.01,retry_max_seconds=0.02),
        coordinator,lambda config,**kwargs:consumer,lambda _:FakePublisher(trace))
    worker.start()
    until(lambda:consumer.closed)
    assert worker.stop()
    assert store.checked==3
    assert consumer.commits==[]
    assert worker.failure_code==KafkaFailureCode.STORAGE_UNAVAILABLE
