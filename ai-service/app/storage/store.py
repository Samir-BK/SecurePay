"""Atomic first-result persistence and fenced durable delivery. Never accesses financial tables."""
from contextlib import contextmanager
from dataclasses import dataclass
from datetime import datetime
import hashlib
from uuid import UUID, uuid4
import psycopg
from psycopg.rows import dict_row
from app.kafka.config import REQUEST_TOPIC, ASSESSMENT_TOPIC
from app.kafka.dead_letter import DLQ_TOPIC, diagnostic, digest, safe_ids
from app.kafka.errors import KafkaFailure, KafkaFailureCode
from app.kafka.processor import PreparedAssessment
from securepay_fraud.events import parse_event
from .migrate import verify_schema


@dataclass(frozen=True)
class Delivery:
    id: UUID
    key: str
    value: bytes
    topic: str
    done: bool
    token: UUID | None = None
    attempts: int = 0


class StorageFailure(KafkaFailure):
    def __init__(self, *, transient=True):
        super().__init__(KafkaFailureCode.STORAGE_UNAVAILABLE if transient else KafkaFailureCode.STORAGE_INTEGRITY,
                         transient=transient)


class Pending:
    def __init__(self, delay=0.1): self.delay = max(0.01, delay)


class RiskStore:
    def __init__(self, database, kafka, retry_policy, connect=psycopg.connect):
        self.database, self.kafka, self.retry = database, kafka, retry_policy
        self.connect = connect

    @contextmanager
    def connection(self):
        try:
            with self.connect(**self.database.connection_kwargs()) as conn:
                verify_schema(conn, self.database)
                yield conn
        except KafkaFailure:
            raise
        except psycopg.Error as error:
            transient = isinstance(error, (psycopg.OperationalError, psycopg.InterfaceError)) or error.sqlstate in ('40001','40P01','55P03','57014')
            raise StorageFailure(transient=transient) from None
        except ValueError:
            raise StorageFailure(transient=False) from None

    def check_connection(self):
        with self.connection() as conn:
            conn.execute('SELECT 1')

    def _output(self, conn, identity):
        row = conn.execute('''SELECT o.*,a.result_bytes,a.result_sha256 FROM risk.outbox o
            LEFT JOIN risk.assessments a ON a.request_id=o.assessment_request_id WHERE o.id=%s''',
            (identity,)).fetchone() if conn.row_factory == dict_row else None
        if row is None:
            with conn.cursor(row_factory=dict_row) as cur:
                row = cur.execute('''SELECT o.*,a.result_bytes,a.result_sha256 FROM risk.outbox o
                    LEFT JOIN risk.assessments a ON a.request_id=o.assessment_request_id WHERE o.id=%s''', (identity,)).fetchone()
        if row is None:
            raise StorageFailure(transient=False)
        data = bytes(row['result_bytes'] if row['kind']=='ASSESSMENT' else row['diagnostic_bytes'])
        expected = bytes(row['result_sha256'] if row['kind']=='ASSESSMENT' else row['diagnostic_sha256'])
        if hashlib.sha256(data).digest() != expected:
            raise StorageFailure(transient=False)
        return Delivery(row['id'], row['message_key'], data, row['topic'], row['first_delivered_at'] is not None,
                        row['lease_token'], row['attempts'])

    def _diagnostic(self, conn, source, reason, *, job=None, conflict=False):
        identity, key, data = diagnostic(*source, reason, assessment_may_exist=conflict)
        conn.execute('''INSERT INTO risk.outbox(id,request_id,kind,topic,message_key,diagnostic_bytes,
            diagnostic_sha256,canonical,max_attempts) VALUES (%s,%s,'DEAD_LETTER',%s,%s,%s,%s,%s,%s)
            ON CONFLICT(id) DO NOTHING''', (identity, job, DLQ_TOPIC, key, data, hashlib.sha256(data).digest(),
                                          job is not None, self.kafka.publication_max_attempts))
        output = self._output(conn, identity)
        if job is not None:
            conn.execute('''UPDATE risk.requests SET active_output=%s,state=%s,processing_token=NULL,
                processing_until=NULL,updated_at=clock_timestamp(),last_error=%s WHERE request_id=%s''',
                (identity, 'DEAD_LETTERED' if output.done else 'PREPARED', reason, job))
        return output

    def prepare(self, topic, partition, offset, key, value, processor):
        """Lookup before model/policy/expiry checks. Reserve attempts durably before inference."""
        source = (topic, partition, offset, key, value)
        if topic != REQUEST_TOPIC or partition < 0 or offset < 0:
            raise KafkaFailure(KafkaFailureCode.INVALID_REQUEST, transient=False)
        ids = safe_ids(value)
        body_hash, key_hash = digest(value), digest(key)
        with self.connection() as conn:
            if ids[0] is not None:
                conn.execute("""INSERT INTO risk.input_identities(event_id,body_sha256,key_sha256)
                    VALUES (%s,%s,%s) ON CONFLICT DO NOTHING""",(ids[0],body_hash,key_hash))
                binding=conn.execute('SELECT body_sha256,key_sha256 FROM risk.input_identities WHERE event_id=%s',(ids[0],)).fetchone()
                if binding!=(body_hash,key_hash):
                    return self._diagnostic(conn,source,'CONFLICTING_PAYLOAD',conflict=True)
            with conn.cursor(row_factory=dict_row) as cur:
                previous = cur.execute('SELECT * FROM risk.requests WHERE request_id=%s', (ids[0],)).fetchone() if ids[0] else None
            if previous and (bytes(previous['body_sha256']) != body_hash or bytes(previous['key_sha256']) != key_hash):
                return self._diagnostic(conn, source, 'CONFLICTING_PAYLOAD', conflict=True)
            try:
                request = parse_event(value, 'request')
                if not isinstance(key, bytes) or key.decode('utf-8') != str(request.paymentId):
                    raise ValueError()
            except Exception:
                return self._diagnostic(conn, source, 'INVALID_REQUEST')
            p = request.payload
            conn.execute('''INSERT INTO risk.requests(request_id,assessment_id,payment_id,generation,source_topic,
                source_partition,source_offset,request_key,body,body_sha256,key_sha256,deadline,model_eligible,max_attempts)
                VALUES (%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s) ON CONFLICT DO NOTHING''',
                (request.eventId,p.assessmentId,request.paymentId,p.assessmentGeneration,topic,partition,offset,
                 key.decode(),value,body_hash,key_hash,datetime.fromisoformat(p.assessmentDeadline),p.model_eligible,
                 self.kafka.evaluation_max_attempts))
            with conn.cursor(row_factory=dict_row) as cur:
                row = cur.execute('SELECT *,clock_timestamp() AS now FROM risk.requests WHERE request_id=%s FOR UPDATE SKIP LOCKED', (request.eventId,)).fetchone()
            if row is None:
                existing=conn.execute('SELECT body_sha256,key_sha256 FROM risk.requests WHERE request_id=%s',(request.eventId,)).fetchone()
                if existing == (body_hash,key_hash):
                    return Pending()
            if row is None or bytes(row['body_sha256']) != body_hash or bytes(row['key_sha256']) != key_hash:
                return self._diagnostic(conn, source, 'CONFLICTING_PAYLOAD', conflict=True)
            if row['active_output'] is not None:
                return self._output(conn, row['active_output'])
            if row['processing_until'] and row['processing_until'] > row['now']:
                return Pending(min(0.5,(row['processing_until']-row['now']).total_seconds()))
            if row['attempts'] >= row['max_attempts']:
                return self._diagnostic(conn, source, 'RETRY_EXHAUSTED', job=request.eventId)
            if row['next_attempt_at'] > row['now']:
                return Pending(min(0.5,(row['next_attempt_at']-row['now']).total_seconds()))
            token = uuid4()
            conn.execute('''UPDATE risk.requests SET attempts=attempts+1,processing_token=%s,
                processing_until=clock_timestamp()+(%s*interval '1 second'),updated_at=clock_timestamp() WHERE request_id=%s''',
                (token,self.kafka.evaluation_lease_seconds,request.eventId))
        # Claim commit above makes attempts survive process death; the next transaction owns computation.
        with self.connection() as conn:
            with conn.cursor(row_factory=dict_row) as cur:
                row = cur.execute('SELECT *,clock_timestamp() AS now FROM risk.requests WHERE request_id=%s FOR UPDATE', (request.eventId,)).fetchone()
            if row['active_output'] is not None:
                return self._output(conn,row['active_output'])
            if row['processing_token'] != token or row['processing_until'] <= row['now']:
                return Pending()
            try:
                prepared = processor.process(topic,key,value)
            except KafkaFailure as failure:
                if failure.code in {KafkaFailureCode.MODEL_MISMATCH,KafkaFailureCode.EXPIRED_REQUEST,KafkaFailureCode.UNSUPPORTED_INPUT}:
                    return self._diagnostic(conn,source,failure.code.value,job=request.eventId)
                if failure.code != KafkaFailureCode.INFERENCE_FAILED:
                    raise
                if row['attempts'] >= row['max_attempts']:
                    return self._diagnostic(conn,source,'RETRY_EXHAUSTED',job=request.eventId)
                delay = self.retry.delay(row['attempts'])
                conn.execute('''UPDATE risk.requests SET state='RETRY_WAIT',last_error='INFERENCE_FAILED',processing_token=NULL,
                    processing_until=NULL,next_attempt_at=clock_timestamp()+(%s*interval '1 second'),updated_at=clock_timestamp()
                    WHERE request_id=%s''',(delay,request.eventId))
                return Pending(delay)
            current = conn.execute('SELECT processing_until>clock_timestamp() FROM risk.requests WHERE request_id=%s',(request.eventId,)).fetchone()[0]
            if not current:
                return Pending()
            event = parse_event(prepared.value,'assessment')
            event.validate_request(request)
            a = event.payload
            conn.execute('''INSERT INTO risk.assessments(request_id,assessment_id,payment_id,event_id,model_version,model_digest,
                probability,threshold,outcome,result_bytes,result_sha256) VALUES (%s,%s,%s,%s,%s,%s,%s,%s,%s,%s,%s)''',
                (request.eventId,p.assessmentId,request.paymentId,event.eventId,a.modelVersion,bytes.fromhex(a.modelDigest),
                 a.riskScore,a.threshold,a.outcome,prepared.value,hashlib.sha256(prepared.value).digest()))
            conn.execute('''INSERT INTO risk.outbox(id,request_id,assessment_request_id,kind,topic,message_key,canonical,max_attempts)
                VALUES (%s,%s,%s,'ASSESSMENT',%s,%s,true,%s)''',
                (event.eventId,request.eventId,request.eventId,ASSESSMENT_TOPIC,prepared.key,self.kafka.publication_max_attempts))
            conn.execute('''UPDATE risk.requests SET state='PREPARED',active_output=%s,processing_token=NULL,processing_until=NULL,
                last_error=NULL,updated_at=clock_timestamp() WHERE request_id=%s''', (event.eventId,request.eventId))
            return self._output(conn,event.eventId)

    def claim(self, identity):
        with self.connection() as conn:
            with conn.cursor(row_factory=dict_row) as cur:
                row = cur.execute('SELECT *,clock_timestamp() AS now FROM risk.outbox WHERE id=%s FOR UPDATE',(identity,)).fetchone()
            if not row:
                raise StorageFailure(transient=False)
            if row['first_delivered_at'] is not None:
                return self._output(conn,identity)
            if row['state']=='HOLD':
                raise KafkaFailure(KafkaFailureCode.DELIVERY_HELD,transient=False)
            if row['lease_until'] and row['lease_until']>row['now']:
                return Pending(min(0.5,(row['lease_until']-row['now']).total_seconds()))
            if row['attempts']>=row['max_attempts']:
                conn.execute("UPDATE risk.outbox SET state='HOLD',lease_token=NULL,lease_until=NULL,last_error='RETRY_EXHAUSTED' WHERE id=%s",(identity,))
                result = None
            elif row['next_attempt_at']>row['now']:
                return Pending(min(0.5,(row['next_attempt_at']-row['now']).total_seconds()))
            else:
                token=uuid4()
                conn.execute('''UPDATE risk.outbox SET state='CLAIMED',attempts=attempts+1,lease_token=%s,
                    lease_until=clock_timestamp()+(%s*interval '1 second') WHERE id=%s''',
                    (token,self.kafka.publication_lease_seconds,identity))
                result=self._output(conn,identity)
        if result is None:
            raise KafkaFailure(KafkaFailureCode.DELIVERY_HELD,transient=False)
        return result

    def failed_delivery(self, delivery, failure):
        delay=self.retry.delay(delivery.attempts)
        with self.connection() as conn:
            row=conn.execute('''UPDATE risk.outbox SET state=CASE WHEN attempts>=max_attempts OR %s THEN 'HOLD' ELSE 'READY' END,
                lease_token=NULL,lease_until=NULL,last_error=%s,next_attempt_at=clock_timestamp()+(%s*interval '1 second')
                WHERE id=%s AND lease_token=%s AND lease_until>clock_timestamp() RETURNING state''',
                (not failure.transient,failure.code.value,delay,delivery.id,delivery.token)).fetchone()
            if not row:
                raise KafkaFailure(KafkaFailureCode.LEASE_LOST,transient=True)
            held=row[0]=='HOLD'
        if held:
            raise KafkaFailure(KafkaFailureCode.DELIVERY_HELD,transient=False)
        return Pending(delay)

    def confirm(self, delivery):
        with self.connection() as conn:
            row=conn.execute('''UPDATE risk.outbox SET state='DELIVERED',first_delivered_at=coalesce(first_delivered_at,clock_timestamp()),
                lease_token=NULL,lease_until=NULL,last_error=NULL WHERE id=%s AND lease_token=%s
                AND lease_until>clock_timestamp() RETURNING request_id,canonical,kind''',(delivery.id,delivery.token)).fetchone()
            if not row:
                ack=conn.execute('SELECT first_delivered_at IS NOT NULL FROM risk.outbox WHERE id=%s',(delivery.id,)).fetchone()
                if not ack or not ack[0]:
                    raise KafkaFailure(KafkaFailureCode.LEASE_LOST,transient=True)
            elif row[1]:
                conn.execute('''UPDATE risk.requests SET state=%s,updated_at=clock_timestamp()
                    WHERE request_id=%s AND active_output=%s''',('COMPLETE' if row[2]=='ASSESSMENT' else 'DEAD_LETTERED',row[0],delivery.id))
        return True

    def due_output(self):
        with self.connection() as conn:
            row=conn.execute('''SELECT id FROM risk.outbox WHERE state IN ('READY','CLAIMED')
                AND next_attempt_at<=clock_timestamp() AND (lease_until IS NULL OR lease_until<=clock_timestamp())
                ORDER BY created_at,id LIMIT 1''').fetchone()
            return row[0] if row else None

    def due_request(self):
        with self.connection() as conn:
            row=conn.execute('''SELECT source_topic,source_partition,source_offset,request_key,body FROM risk.requests
                WHERE state IN ('READY','RETRY_WAIT') AND active_output IS NULL AND next_attempt_at<=clock_timestamp()
                    AND (processing_until IS NULL OR processing_until<=clock_timestamp())
                ORDER BY created_at,request_id LIMIT 1''').fetchone()
            return (row[0],row[1],row[2],row[3].encode(),bytes(row[4])) if row else None
