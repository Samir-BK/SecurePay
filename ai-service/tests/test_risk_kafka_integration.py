"""Kafka + risk PostgreSQL recovery windows. No Java cutover or financial database is used."""
from datetime import datetime, timedelta, timezone
import json
import hashlib
from copy import deepcopy
import joblib
import os
import subprocess
import sys
from threading import Timer
from time import sleep
from types import SimpleNamespace
from uuid import uuid4, UUID
import psycopg
import pytest
from app.kafka.consumer import KafkaWorker
from app.kafka.config import REQUEST_TOPIC
from app.kafka.dead_letter import DLQ_TOPIC, DeadLetterEvent
from app.kafka.errors import KafkaFailureCode
from app.kafka.processor import AssessmentProcessor
from app.kafka.retry import RetryPolicy
from app.recovery import RecoveryCoordinator
from app.storage.store import RiskStore, StorageFailure
from app.storage.intervene import intervene
from securepay_fraud.events import parse_event
from securepay_fraud.model_loader import load_trusted_model
from securepay_fraud.predictor import Predictor
from test_kafka_integration import (broker, fresh_request, settings_for, send, result_observer, observer,
                                    offset, receive, durable_worker, until)
from test_risk_storage_integration import rows

pytestmark=pytest.mark.integration


def diagnostic_observer(broker):
    from confluent_kafka import TopicPartition, OFFSET_BEGINNING
    consumer=observer(broker,'dlq-observer-'+uuid4().hex)
    consumer.assign([TopicPartition(DLQ_TOPIC,0,OFFSET_BEGINNING)])
    return consumer


@pytest.mark.parametrize('crash_stage',['PERSISTED','KAFKA_ACK'])
def test_crash_after_persistence_or_ack_replays_identical_result_under_model_upgrade(broker,risk_database,artifact,crash_stage,tmp_path,fitted_model):
    settings=settings_for(broker)
    request=fresh_request(artifact)
    results,inspector=result_observer(broker),observer(broker,settings.group_id)
    replacement=None
    child_code='''
import json,os,time
from app.kafka.config import KafkaSettings
from app.kafka.consumer import KafkaWorker
from app.kafka.producer import AssessmentProducer
from app.kafka.processor import AssessmentProcessor
from app.kafka.retry import RetryPolicy
from app.recovery import RecoveryCoordinator
from app.storage.config import DatabaseSettings
from app.storage.store import RiskStore
from securepay_fraud.config import Settings
from securepay_fraud.model_loader import load_trusted_model
from securepay_fraud.predictor import Predictor
class DieAfterAck(AssessmentProducer):
    def publish(self,*args):
        if os.environ['RISK_TEST_CRASH_STAGE']=='PERSISTED':os._exit(94)
        super().publish(*args)
        os._exit(93)
settings=KafkaSettings.model_validate_json(os.environ['RISK_TEST_KAFKA'])
model=Settings.model_validate_json(os.environ['RISK_TEST_MODEL'])
store=RiskStore(DatabaseSettings.from_environment(),settings,RetryPolicy(0.02,0.05))
recovery=RecoveryCoordinator(store,AssessmentProcessor(Predictor(load_trusted_model(model)),model),settings)
worker=KafkaWorker(settings,recovery,producer_factory=DieAfterAck)
worker.start()
while True:time.sleep(0.1)
'''
    try:
        send(broker,request)
        child=subprocess.run([sys.executable,'-c',child_code],env={**os.environ,'RISK_TEST_KAFKA':settings.model_dump_json(),
                             'RISK_TEST_MODEL':artifact.model_dump_json(),'RISK_TEST_CRASH_STAGE':crash_stage},capture_output=True,timeout=25)
        assert child.returncode==(93 if crash_stage=='KAFKA_ACK' else 94)
        first=receive(results)[0] if crash_stage=='KAFKA_ACK' else None
        if first is None:assert results.poll(0.2) is None
        stored=rows(risk_database,'SELECT result_bytes FROM risk.assessments')[0][0]
        assert offset(inspector)<0
        assert rows(risk_database,'SELECT count(*) FROM risk.assessments')==[(1,)]
        assert rows(risk_database,'SELECT first_delivered_at IS NULL FROM risk.outbox')==[(True,)]
        # A different version and a failing scorer must not replace the first committed bytes.
        new_model=deepcopy(fitted_model)
        for fold in new_model.calibrated_classifiers_:
            for tree in fold.estimator.estimators_:
                tree.tree_.value[:,:,0]=0
                tree.tree_.value[:,:,1]=1
        binary=tmp_path/'upgraded-test-model.joblib'
        metadata=tmp_path/'upgraded-test-metadata.json'
        joblib.dump(new_model,binary)
        meta=json.loads(artifact.metadata_path.read_text());meta['model_version']='2.0.0'
        metadata.write_text(json.dumps(meta))
        changed=artifact.model_copy(update={'model_path':binary,'metadata_path':metadata,'model_version':'2.0.0',
            'expected_sha256':hashlib.sha256(binary.read_bytes()).hexdigest()})
        replacement_predictor=Predictor(load_trusted_model(changed))
        assert replacement_predictor.predict({'amount':'10.25','sender_balance':'100.00','recipient_balance':'20.00'}).outcome=='REVIEW_REQUIRED'
        upgraded=AssessmentProcessor(replacement_predictor,changed)
        def forbidden(*args):raise AssertionError('Model upgrade must not re-score a stored decision')
        upgraded.process=forbidden
        store=RiskStore(risk_database.settings,settings,RetryPolicy(0.02,0.05))
        replacement=KafkaWorker(settings,RecoveryCoordinator(store,upgraded,settings))
        replacement.start()
        second=receive(results)[0]
        assert second.value()==stored
        if first is not None:assert first.value()==second.value()
        assert parse_event(second.value(),'assessment').payload.modelVersion=='1.0.0'
        until(lambda:offset(inspector)==1)
        assert rows(risk_database,'SELECT attempts FROM risk.requests')==[(1,)]
    finally:
        if replacement:assert replacement.stop()
        results.close();inspector.close()


@pytest.mark.parametrize('after_commit',[False,True])
def test_database_confirmation_failure_does_not_republish_or_skip(broker,risk_database,artifact,after_commit):
    settings=settings_for(broker)
    class LostConfirmation(RiskStore):
        calls=0
        def confirm(self,delivery):
            self.calls+=1
            if self.calls==1:
                if after_commit:super().confirm(delivery)
                raise StorageFailure()
            return super().confirm(delivery)
    store=LostConfirmation(risk_database.settings,settings,RetryPolicy(0.02,0.05))
    processor=AssessmentProcessor(Predictor(load_trusted_model(artifact)),artifact)
    worker=KafkaWorker(settings,RecoveryCoordinator(store,processor,settings))
    results,inspector=result_observer(broker),observer(broker,settings.group_id)
    try:
        send(broker,fresh_request(artifact));worker.start()
        receive(results)
        until(lambda:offset(inspector)==1)
        assert results.poll(0.3) is None
        assert store.calls==2
        assert rows(risk_database,'SELECT attempts FROM risk.outbox')==[(1,)]
    finally:
        assert worker.stop();results.close();inspector.close()


def test_database_outage_retries_without_committing_input_and_recovers(broker,risk_database,artifact):
    settings=settings_for(broker)
    worker=durable_worker(settings,artifact,risk_database)
    results,inspector=result_observer(broker),observer(broker,settings.group_id)
    timer=None
    try:
        worker.start();until(lambda:worker.ready)
        risk_database.container.pause()
        timer=Timer(3.0,risk_database.container.unpause);timer.start()
        request=fresh_request(artifact)
        send(broker,request)
        sleep(0.2)
        assert offset(inspector)<0
        receive(results)
        until(lambda:offset(inspector)==1)
        assert worker.failure_code is None
        assert rows(risk_database,'SELECT count(*) FROM risk.assessments')==[(1,)]
    finally:
        if timer:timer.join()
        risk_database.container.reload()
        if risk_database.container.attrs['State'].get('Paused'):risk_database.container.unpause()
        assert worker.stop();results.close();inspector.close()


def test_broker_timeout_retries_the_original_durable_bytes(broker,risk_database,artifact):
    from app.kafka.producer import AssessmentProducer
    settings=settings_for(broker)
    timers=[]
    class TemporaryOutage(AssessmentProducer):
        calls=0
        values=[]
        def publish(self,prepared,stop,deadline):
            self.calls+=1;self.values.append(prepared.value)
            if self.calls==1:
                broker.container.pause()
                timer=Timer(3.0,broker.container.unpause);timers.append(timer);timer.start()
            return super().publish(prepared,stop,deadline)
    publisher=TemporaryOutage(settings)
    store=RiskStore(risk_database.settings,settings,RetryPolicy(0.02,0.05))
    processor=AssessmentProcessor(Predictor(load_trusted_model(artifact)),artifact)
    worker=KafkaWorker(settings,RecoveryCoordinator(store,processor,settings),producer_factory=lambda _:publisher)
    results,inspector=result_observer(broker),observer(broker,settings.group_id)
    try:
        send(broker,fresh_request(artifact));worker.start()
        receive(results)
        until(lambda:offset(inspector)==1)
        assert publisher.calls>=2
        assert all(value==publisher.values[0] for value in publisher.values)
        assert rows(risk_database,'SELECT count(*) FROM risk.assessments')==[(1,)]
    finally:
        for timer in timers:timer.join()
        broker.container.reload()
        if broker.container.attrs['State'].get('Paused'):broker.container.unpause()
        assert worker.stop();results.close();inspector.close()


def test_confirmed_dead_letter_requires_audited_fresh_intervention_before_assessment(broker,risk_database,artifact):
    settings=settings_for(broker)
    request=fresh_request(artifact)
    wrong_model=artifact.model_copy(update={'model_version':'2.0.0'})
    store=RiskStore(risk_database.settings,settings,RetryPolicy(0.02,0.05))
    wrong=AssessmentProcessor(Predictor(load_trusted_model(artifact)),wrong_model)
    first=KafkaWorker(settings,RecoveryCoordinator(store,wrong,settings))
    dlq,results,inspector=diagnostic_observer(broker),result_observer(broker),observer(broker,settings.group_id)
    second=None
    try:
        send(broker,request);first.start()
        diagnostic=receive(dlq)[0]
        until(lambda:first.failure_code is not None)
        assert first.stop()
        assert first.failure_code==KafkaFailureCode.DEAD_LETTERED
        assert offset(inspector)==1
        assert results.poll(0.3) is None
        assert rows(risk_database,'SELECT count(*) FROM risk.assessments')==[(0,)]
        body=DeadLetterEvent.model_validate_json(diagnostic.value())
        assert body.reasonCode=='MODEL_MISMATCH'
        assert str(body.paymentId)==request['paymentId']
        operation=uuid4()
        for _ in range(2):
            intervene(risk_database.settings,risk_database.credentials,operation,UUID(request['eventId']),
                      'RESUME_EVALUATION','integration-operator','MODEL_RESTORED',1)
        second=durable_worker(settings,artifact,risk_database);second.start()
        result=receive(results)[0]
        assert parse_event(result.value(),'assessment').payload.modelVersion=='1.0.0'
        until(lambda:rows(risk_database,"SELECT state FROM risk.requests")==[('COMPLETE',)])
        assert offset(inspector)==1  # background recovery did not invent or advance input records
        assert rows(risk_database,'SELECT attempts,max_attempts FROM risk.requests')==[(2,4)]
        assert rows(risk_database,'SELECT count(*) FROM risk.interventions')==[(1,)]
        assert rows(risk_database,"SELECT diagnostic_bytes FROM risk.outbox WHERE kind='DEAD_LETTER'")==[(diagnostic.value(),)]
    finally:
        assert first.stop()
        if second:assert second.stop()
        dlq.close();results.close();inspector.close()


def test_out_of_range_group_offset_fails_closed_instead_of_resetting(broker,risk_database,artifact):
    from confluent_kafka import TopicPartition
    settings=settings_for(broker)
    send(broker,fresh_request(artifact))
    inspector=observer(broker,settings.group_id)
    results=result_observer(broker)
    worker=durable_worker(settings,artifact,risk_database)
    try:
        inspector.assign([TopicPartition(REQUEST_TOPIC,0,0)])
        committed=inspector.commit(offsets=[TopicPartition(REQUEST_TOPIC,0,10)],asynchronous=False)
        assert committed[0].error is None
        worker.start()
        until(lambda:worker.failure_code is not None)
        assert worker.stop()
        assert worker.failure_code==KafkaFailureCode.CONSUMPTION_FAILED
        assert offset(inspector)==10
        assert results.poll(0.3) is None
        assert rows(risk_database,'SELECT count(*) FROM risk.assessments')==[(0,)]
    finally:
        assert worker.stop();results.close();inspector.close()
