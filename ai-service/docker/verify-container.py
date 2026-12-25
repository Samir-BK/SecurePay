"""Disposable Compose verification using the reviewed artifact; never starts the financial DB.
Run from anywhere: python3 ai-service/docker/verify-container.py
Requires Docker Compose v2 with !reset support. No host Python packages required.
"""
import hashlib
import json
import os
from pathlib import Path
import secrets
import subprocess
import tempfile
import time
from uuid import uuid4

ROOT = Path(__file__).resolve().parents[2]


def main():
    project = "securepay-fraud-test-" + uuid4().hex[:12]
    model = ROOT / "ml/artifacts/fraud_model.joblib"
    metadata = ROOT / "ml/artifacts/model_metadata.json"
    # Approved independently reviewed artifact digest, not a dynamic trust-on-first-use pin.
    approved = "d41ae85a1fd765b2e4381cac3f3610045e62d6fb0de452cb1b4e7864613be747"
    assert hashlib.sha256(model.read_bytes()).hexdigest() == approved
    original_metadata = hashlib.sha256(metadata.read_bytes()).hexdigest()
    with tempfile.TemporaryDirectory(prefix="securepay-fraud-compose-") as temporary:
        folder = Path(temporary)
        env = dict(os.environ)
        # Do not inherit developer Kafka groups, model paths, credentials or Compose settings.
        for name in list(env):
            if name.startswith(("FRAUD_", "COMPOSE_")):
                del env[name]
        env.update(DB_NAME="unused", DB_USERNAME="unused", DB_PASSWORD="unused",
                   FRAUD_MODEL_FILE=str(model), FRAUD_METADATA_FILE=str(metadata),
                   FRAUD_EXPECTED_SHA256=approved, FRAUD_EXPECTED_METADATA_SHA256=original_metadata,
                   FRAUD_MODEL_VERSION="1.0.0", FRAUD_KAFKA_GROUP_ID=project)
        for kind in ("ADMIN", "APP", "MIGRATOR"):
            path = folder / kind.lower()
            path.write_text(secrets.token_urlsafe(32))
            path.chmod(0o644)  # Host temp directory remains private; non-root bind-secret readers need access.
            env[f"FRAUD_DB_{kind}_PASSWORD_FILE"] = str(path)
        override = folder / "isolated.yaml"
        override.write_text(f"services:\n  kafka:\n    ports: !reset []\n  fraud-service:\n    image: {project}:test\n  fraud-migrate:\n    image: {project}:test\n")
        base = ["docker", "compose", "--env-file", "/dev/null", "-p", project,
                "-f", str(ROOT / "compose.yaml"), "-f", str(override), "--profile", "fraud"]

        def compose(*args, check=True):
            result = subprocess.run(base + list(args), env=env, text=True, capture_output=True)
            if check and result.returncode:
                # Logs/config may contain secrets: surface command category only.
                detail = result.stderr[-3000:]
                for kind in ("ADMIN", "APP", "MIGRATOR"):
                    detail = detail.replace((folder / kind.lower()).read_text(), "[REDACTED]")
                raise RuntimeError("Isolated Compose operation failed: " + args[0] + "\n" + detail)
            return result

        def python(code):
            result = compose("exec", "-T", "fraud-service", "python", "-c", code)
            return result.stdout.strip()

        def wait_ready():
            deadline = time.monotonic() + 120
            while time.monotonic() < deadline:
                result = compose("exec", "-T", "fraud-service", "python", "-c",
                    "import urllib.request; urllib.request.urlopen('http://127.0.0.1:8000/ready',timeout=2).close()", check=False)
                if result.returncode == 0:
                    return
                time.sleep(1)
            raise AssertionError("Isolated fraud service did not become ready")

        def query(sql):
            return json.loads(python("import json,psycopg; from app.storage.config import DatabaseSettings; "
                "from app.container_entrypoint import load_secrets; load_secrets(); "
                "c=psycopg.connect(**DatabaseSettings.from_environment().connection_kwargs()); "
                f"print(json.dumps(c.execute({sql!r}).fetchall(),default=str))"))

        try:
            rendered = json.loads(compose("config", "--format", "json").stdout)
            assert rendered["services"]["fraud-service"]["tmpfs"] == ["/tmp:size=64m,mode=1777"]
            assert rendered["services"]["fraud-migrate"]["tmpfs"] == ["/tmp:size=16m,mode=1777"]
            assert not rendered["services"]["kafka"].get("ports")
            assert not rendered["services"]["fraud-service"].get("ports")
            assert not rendered["services"]["risk-postgres"].get("ports")
            compose("build", "fraud-service")
            compose("up", "-d", "--wait", "kafka", "risk-postgres")
            # Test fixture mirrors KafkaTopicConfig; production provisioning stays in Spring.
            for name, days in (("payment-requests",7),("fraud-assessments",7),("payment-events",30)):
                for suffix, retention in (("",days),(".dlq",14)):
                    compose("exec", "-T", "kafka", "/opt/kafka/bin/kafka-topics.sh", "--bootstrap-server", "kafka:19092",
                        "--create", "--if-not-exists", "--topic", f"securepay.{name}.v1{suffix}",
                        "--partitions", "3", "--replication-factor", "1", "--config", "cleanup.policy=delete",
                        "--config", f"retention.ms={retention*86400000}", "--config", "min.insync.replicas=1",
                        "--config", "unclean.leader.election.enable=false")
            compose("up", "-d", "--wait", "fraud-service")
            wait_ready()
            # Runtime footprint and trust roots must survive base-image changes.
            python("import importlib.util,ssl,sqlite3,ctypes,confluent_kafka,psycopg; "
                "assert importlib.util.find_spec('pip') is None; "
                "assert ssl.create_default_context().cert_store_stats()['x509_ca'] > 0; "
                "ctypes.CDLL('libstdc++.so.6'); sqlite3.connect(':memory:').execute('SELECT 1')")
            # Evidence required by the exact, expiring OS advisory exceptions.
            python("import os,pathlib,subprocess,locale; "
                "assert os.environ['LC_ALL']=='C.UTF-8'; "
                "assert not pathlib.Path('/usr/lib/systemd/systemd-homed').exists(); "
                "assert subprocess.run(['perl','-MArchive::Tar','-e','1'],capture_output=True).returncode!=0; "
                "assert not pathlib.Path('/usr/lib/locale/yi_US').exists()")
            assert python("import os; print(os.getuid())") == "10001"
            assert python("import os; print('FRAUD_DB_MIGRATION_PASSWORD_FILE' in os.environ)") == "False"
            assert python("import pathlib; print(pathlib.Path('/run/secrets/risk_migrator_password').exists())") == "False"
            request = json.loads((ROOT / "backend/src/test/resources/contracts/payment-requested-v2.json").read_text())
            from datetime import datetime, timedelta, timezone
            request["occurredAt"] = datetime.now(timezone.utc).isoformat().replace("+00:00","Z")
            request["payload"]["assessmentDeadline"] = (datetime.now(timezone.utc)+timedelta(minutes=10)).isoformat().replace("+00:00","Z")
            wire = json.dumps(request)

            def send():
                python("from confluent_kafka import Producer; "
                    "p=Producer({'bootstrap.servers':'kafka:19092','enable.idempotence':True,'acks':'all'}); "
                    f"p.produce('securepay.payment-requests.v1',key={request['paymentId']!r},value={wire!r},partition=0); "
                    "assert p.flush(10)==0")

            def wait_offset(expected):
                deadline = time.monotonic()+40
                while time.monotonic()<deadline:
                    value = python("from confluent_kafka import Consumer,TopicPartition; "
                        f"c=Consumer({{'bootstrap.servers':'kafka:19092','group.id':{project!r},'enable.auto.commit':False}}); "
                        "print(c.committed([TopicPartition('securepay.payment-requests.v1',0)],timeout=5)[0].offset); c.close()")
                    if value == str(expected):
                        return
                    time.sleep(0.5)
                raise AssertionError("Input offset was not committed after delivery")

            send();wait_offset(1)
            first = query("SELECT encode(result_sha256,'hex') FROM risk.assessments")
            assert len(first)==1
            assert query("SELECT state FROM risk.requests")==[["COMPLETE"]]
            assert query("SELECT count(*) FROM risk.outbox WHERE state='DELIVERED'")==[[1]]
            # Confirm a real broker result exists, not just a stored decision.
            result = json.loads(python("import json; from confluent_kafka import Consumer,TopicPartition; "
                f"c=Consumer({{'bootstrap.servers':'kafka:19092','group.id':{(project+'-observer')!r},'enable.auto.commit':False}}); "
                "c.assign([TopicPartition('securepay.fraud-assessments.v1',i,0) for i in range(3)]); "
                "m=c.poll(15); assert m is not None and not m.error(); print(m.value().decode()); c.close()"))
            assert result["causationId"]==request["eventId"]
            assert result["payload"]["modelDigest"]==approved
            assert result["payload"]["outcome"] in ("LOW_RISK","REVIEW_REQUIRED")
            compose("stop", "fraud-service")
            stopped_id = compose("ps", "-aq", "fraud-service").stdout.strip()
            stopped = json.loads(subprocess.check_output(["docker", "inspect", stopped_id], text=True))[0]
            assert stopped["State"]["ExitCode"] in (0, 143)  # Uvicorn may re-raise graceful SIGTERM.
            assert "Application shutdown complete" in compose("logs", "--no-color", "fraud-service").stdout
            assert stopped["Config"]["User"] == "10001:10001"
            assert stopped["HostConfig"]["ReadonlyRootfs"]
            assert not stopped["HostConfig"]["Privileged"] and "ALL" in stopped["HostConfig"]["CapDrop"]
            assert "no-new-privileges:true" in stopped["HostConfig"]["SecurityOpt"]
            assert all(not m["RW"] for m in stopped["Mounts"] if m["Destination"].startswith("/models/"))
            # Recreate containers, retaining only this test project's volumes.
            compose("up", "-d", "--force-recreate", "risk-postgres")
            compose("up", "-d", "--wait", "risk-postgres")
            compose("run", "--rm", "--no-deps", "fraud-migrate")  # idempotent migration
            compose("up", "-d", "--force-recreate", "--wait", "fraud-service")
            wait_ready();send();wait_offset(2)
            assert query("SELECT encode(result_sha256,'hex') FROM risk.assessments")==first
            assert query("SELECT attempts FROM risk.requests")==[[1]]
            assert query("SELECT count(*) FROM risk.assessments")==[[1]]
            assert query("SELECT count(*) FROM risk.outbox")==[[1]]
            assert query("SELECT count(*) FROM risk.schema_migrations")==[[1]]
            # Test-only crash injection: commit a second real-model decision, exit before publication.
            # This command is not an application fixture/bean or an approval path.
            compose("stop", "fraud-service")
            recovered = json.loads(wire)
            recovered["eventId"] = str(uuid4())
            recovered["paymentId"] = recovered["correlationId"] = recovered["aggregateId"] = str(uuid4())
            recovered["payload"]["assessmentId"] = str(uuid4())
            recovered_wire = json.dumps(recovered)
            crash_code = (
                "import os; from app.kafka.config import KafkaSettings; "
                "from app.kafka.retry import RetryPolicy; from app.kafka.processor import AssessmentProcessor; "
                "from app.storage.config import DatabaseSettings; from app.storage.store import RiskStore,Delivery; "
                "from securepay_fraud.config import Settings; from securepay_fraud.model_loader import load_trusted_model; "
                "from securepay_fraud.predictor import Predictor; "
                "k=KafkaSettings.from_environment(); m=Settings.from_environment(); "
                "s=RiskStore(DatabaseSettings.from_environment(),k,RetryPolicy(.5,5)); "
                f"d=s.prepare('securepay.payment-requests.v1',0,2,{recovered['paymentId']!r}.encode(),"
                f"{recovered_wire!r}.encode(),AssessmentProcessor(Predictor(load_trusted_model(m)),m)); "
                "assert isinstance(d,Delivery) and not d.done; os._exit(79)"
            )
            crashed = compose("run", "--rm", "--no-deps", "fraud-service", "python", "-c", crash_code, check=False)
            assert crashed.returncode == 79
            compose("up", "-d", "--force-recreate", "--wait", "fraud-service")
            wait_ready()
            deadline = time.monotonic()+40
            while query("SELECT count(*) FROM risk.outbox WHERE state='DELIVERED'") != [[2]]:
                assert time.monotonic()<deadline
                time.sleep(.5)
            saved = query("SELECT encode(result_sha256,'hex') FROM risk.assessments ORDER BY request_id")
            assert len(saved) == 2
            # Publish the corresponding source record; only its explicit next offset may be committed.
            request, wire = recovered, recovered_wire
            send();wait_offset(3)
            assert query("SELECT encode(result_sha256,'hex') FROM risk.assessments ORDER BY request_id") == saved
            assert query("SELECT attempts FROM risk.requests ORDER BY request_id") == [[1],[1]]
            # Verify wrong integrity pin fails closed without modifying the mounted artifact.
            compose("stop", "fraud-service")
            bad = compose("run", "-d", "--no-deps", "-e", "FRAUD_EXPECTED_SHA256="+"0"*64, "fraud-service").stdout.strip()
            try:
                probe_code = 'import urllib.request, urllib.error\ntry:\n    urllib.request.urlopen("http://127.0.0.1:8000/ready", timeout=3)\nexcept urllib.error.HTTPError as error:\n    assert error.code == 503\nelse:\n    raise AssertionError("Invalid model became ready")\n'
                deadline = time.monotonic()+45
                while time.monotonic()<deadline:
                    probe=subprocess.run(["docker","exec",bad,"python","-c",probe_code],capture_output=True,text=True)
                    if probe.returncode == 0:
                        break
                    time.sleep(.5)
                assert probe.returncode==0, "Invalid digest probe failed: " + probe.stderr[-1000:]
            finally:
                subprocess.run(["docker","rm","-f",bad],check=True,capture_output=True)
            assert hashlib.sha256(model.read_bytes()).hexdigest()==approved
            assert hashlib.sha256(metadata.read_bytes()).hexdigest()==original_metadata
            print(json.dumps({"status":"PASS","real_model":True,"assessment_count":2,
                "input_committed_offset":3,"crash_before_publish_recovered":True,"restart_reused_original_result":True,
                "non_root":True,"invalid_digest_not_ready":True,"graceful_sigterm":True,
                "risk_outcome":result["payload"]["outcome"],"risk_score":result["payload"]["riskScore"]}))
        except Exception:
            logs = compose("logs", "--no-color", "--tail", "30", "fraud-service", "fraud-migrate", "risk-postgres", check=False).stdout
            for kind in ("ADMIN", "APP", "MIGRATOR"):
                logs = logs.replace((folder / kind.lower()).read_text(), "[REDACTED]")
            print(logs)
            raise
        finally:
            compose("down", "--volumes", "--remove-orphans")
            subprocess.run(["docker", "image", "rm", project + ":test"], capture_output=True, check=False)


if __name__ == "__main__":
    main()
