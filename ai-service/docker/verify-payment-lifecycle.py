"""Isolated Spring HTTP/Kafka/containerized real-model controlled activation qualification.
Never connects to development services. No runtime policy/approval seed is installed.
"""
import argparse
import base64
from concurrent.futures import ThreadPoolExecutor
from decimal import Decimal
import signal
import shutil
import urllib.request
import urllib.error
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


def port():
    import socket
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        return sock.getsockname()[1]


def main():
    parser = argparse.ArgumentParser()
    parser.add_argument("--backend-jar", type=Path, help="Use an explicitly built current-source test jar")
    parser.add_argument("--browser", action="store_true", help="Run the async real-browser matrix too")
    parser.add_argument("--phase8", action="store_true", help="Include real-model fraud review decisions, recovery and browser qualification")
    args = parser.parse_args()
    project = "securepay-phase7-test-" + uuid4().hex[:12]
    model = ROOT / "ml/artifacts/fraud_model.joblib"
    metadata = ROOT / "ml/artifacts/model_metadata.json"
    # Approved independently reviewed artifact digest, not a dynamic trust-on-first-use pin.
    approved = "d41ae85a1fd765b2e4381cac3f3610045e62d6fb0de452cb1b4e7864613be747"
    assert hashlib.sha256(model.read_bytes()).hexdigest() == approved
    original_metadata = hashlib.sha256(metadata.read_bytes()).hexdigest()
    with tempfile.TemporaryDirectory(prefix="securepay-phase7-compose-") as temporary:
        folder = Path(temporary)
        env = dict(os.environ)
        # Do not inherit developer Kafka groups, model paths, credentials or Compose settings.
        for name in list(env):
            if name.startswith(("FRAUD_", "COMPOSE_")):
                del env[name]
        broker_port, database_port = port(), port()
        env.update(DB_NAME="securepay_phase7_test", DB_USERNAME="phase7", DB_PASSWORD=secrets.token_urlsafe(32),
                   KAFKA_HOST_PORT=str(broker_port),
                   FRAUD_MODEL_FILE=str(model), FRAUD_METADATA_FILE=str(metadata),
                   FRAUD_EXPECTED_SHA256=approved, FRAUD_EXPECTED_METADATA_SHA256=original_metadata,
                   FRAUD_MODEL_VERSION="1.0.0", FRAUD_KAFKA_GROUP_ID=project)
        for kind in ("ADMIN", "APP", "MIGRATOR"):
            path = folder / kind.lower()
            path.write_text(secrets.token_urlsafe(32))
            path.chmod(0o644)  # Host temp directory remains private; non-root bind-secret readers need access.
            env[f"FRAUD_DB_{kind}_PASSWORD_FILE"] = str(path)
        override = folder / "isolated.yaml"
        override.write_text(f"""services:
  postgres:
    container_name: {project}-financial
    ports: !override
      - 127.0.0.1:{database_port}:5432
  fraud-service:
    image: {project}:test
  fraud-migrate:
    image: {project}:test
""")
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
            running = compose("ps", "--status", "running", "-q", "fraud-service").stdout.strip()
            result = (compose("exec", "-T", "fraud-service", "python", "-c", code) if running else
                      compose("run", "--rm", "--no-deps", "fraud-service", "python", "-c", code))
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

        processes = []
        java_env = {k:v for k,v in env.items() if not k.startswith(("SPRING_","JWT_","AUTH_","SECUREPAY_","OUTBOX_","TRANSFER_","FRAUD_"))
                    and k not in ("JAVA_TOOL_OPTIONS","JDK_JAVA_OPTIONS","_JAVA_OPTIONS")}
        vite_port=port()
        java_env.update(AUTH_COOKIE_SECURE="false", AUTH_ALLOWED_ORIGINS=f"http://127.0.0.1:{vite_port}", DB_HOST="127.0.0.1", DB_PORT=str(database_port), DB_NAME=env["DB_NAME"],
            DB_USERNAME=env["DB_USERNAME"], DB_PASSWORD=env["DB_PASSWORD"],
            JWT_SECRET=base64.b64encode(secrets.token_bytes(32)).decode(),JWT_EXPIRATION_SECONDS="900",
            SECUREPAY_KAFKA_ENABLED="true",KAFKA_BOOTSTRAP_SERVERS=f"127.0.0.1:{broker_port}",
            OUTBOX_PUBLISHER_ENABLED="true",OUTBOX_PUBLISHER_POLL_INTERVAL="200ms",
            FRAUD_CONSUMER_ENABLED="true",TRANSFER_ASYNC_ENABLED="true",
            # Every fixture and browser shares one loopback peer; limiter behavior has dedicated backend tests.
            API_AUTH_PER_MINUTE="10000",API_REQUESTS_PER_MINUTE="100000",API_SENSITIVE_PER_MINUTE="10000",
            TRANSFER_FRAUD_POLICY_VERSION="verified-rf-disposable-test",SPRING_CONFIG_LOCATION="classpath:/application.properties")
        api_port = port()
        api_url = f"http://127.0.0.1:{api_port}"
        server = None
        scenarios = []

        def sql(statement, *, risk=False, check=True):
            return compose("exec","-T","risk-postgres" if risk else "postgres","psql","-v","ON_ERROR_STOP=1",
                "-U","postgres" if risk else "phase7","-d","securepay_risk" if risk else "securepay_phase7_test",
                "-Atc",statement,check=check)

        def scalar(statement, *, risk=False):
            return sql(statement,risk=risk).stdout.strip()

        def until(condition, timeout=60):
            deadline=time.monotonic()+timeout
            while time.monotonic()<deadline:
                if condition(): return
                time.sleep(.2)
            raise AssertionError("Disposable lifecycle condition timed out")

        def request(method,path,body=None,token=None,key=None):
            headers={"Content-Type":"application/json"}
            if path=="/api/auth/login":
                with urllib.request.urlopen(api_url+"/api/auth/csrf") as csrf_response:
                    csrf=json.loads(csrf_response.read())["token"]
                    headers.update({"X-CSRF-TOKEN":csrf,"Cookie":"securepay_csrf="+csrf})
            if token:headers["Authorization"]="Bearer "+token
            if key:headers["Idempotency-Key"]=key
            req=urllib.request.Request(api_url+path,data=json.dumps(body,default=str).encode() if body is not None else None,
                headers=headers,method=method)
            try:
                response=urllib.request.urlopen(req,timeout=30)
            except urllib.error.HTTPError as error:
                response=error
            with response:
                raw=response.read()
                return response.status,json.loads(raw,parse_float=Decimal) if raw else None,dict(response.headers)

        def kill_backend():
            # Only this runner's explicitly created child is eligible for crash injection.
            assert server is not None and server in processes and server.poll() is None
            server.kill();server.wait(10)

        def start_backend(enabled=True):
            nonlocal server
            if server is not None:
                server.terminate()
                try:server.wait(45)
                except subprocess.TimeoutExpired:server.kill();server.wait()
            java_env["TRANSFER_ASYNC_ENABLED"]="true" if enabled else "false"
            log=open(folder/"backend.log","a")
            java=Path(java_env.get("JAVA_HOME",""))/"bin/java" if java_env.get("JAVA_HOME") else Path("java")
            server=subprocess.Popen([str(java),"-jar",str(jar),"--server.address=127.0.0.1",f"--server.port={api_port}"],
                env=java_env,cwd=folder,stdout=log,stderr=log)
            processes.append(server)
            def healthy():
                assert server.poll() is None,"Disposable backend exited"
                try:return request("GET","/actuator/health")[0]==200
                except (OSError,TimeoutError):return False
            until(healthy,120)

        def customer():
            credentials={"firstName":"Phase7","lastName":"Test","email":str(uuid4())+"@securepay.test",
                         "password":secrets.token_urlsafe(24)}
            code,user,_=request("POST","/api/auth/register",credentials);assert code==201
            code,login,_=request("POST","/api/auth/login",{k:credentials[k] for k in ("email","password")});assert code==200
            token=login["accessToken"]
            code,account,_=request("POST","/api/accounts",token=token);assert code==201
            return {"id":user["id"],"account":account["id"],"token":token,"credentials":credentials}

        def fund(account,amount):
            code,payment,_=request("POST","/api/admin/payments/funding",{"destinationAccountId":account,"amount":amount},admin_token,str(uuid4()))
            assert code==201 and payment["status"]=="COMPLETED"
            return payment

        def pair(balance="100.00",recipient="20.00"):
            source,destination=customer(),customer()
            fund(source["account"],balance)
            if Decimal(recipient):fund(destination["account"],recipient)
            return source,destination

        def transfer(source,destination,amount="10.25",key=None,expected=201):
            key=key or str(uuid4())
            body={"sourceAccountId":source["account"],"destinationAccountId":destination["account"],"amount":amount}
            code,payment,headers=request("POST","/api/payments/transfers",body,source["token"],key)
            assert code==expected,("transfer HTTP",code)
            if code==201:assert payment["status"]=="PENDING"
            return payment,key,body,headers

        def status(source,payment):
            code,value,_=request("GET","/api/payments/"+payment,token=source["token"])
            assert code==200
            return value["status"]

        def terminal(source,payment,expected="COMPLETED"):
            until(lambda:status(source,payment)==expected)

        def no_post(payment):
            assert scalar(f"SELECT count(*) FROM ledger_journals WHERE payment_id='{payment}'")=="0"
            assert scalar(f"SELECT status FROM payments WHERE id='{payment}'")=="PENDING"

        def balance(account):
            return Decimal(scalar(f"SELECT balance FROM bank_accounts WHERE id='{account}'"))

        def risk_result(payment):
            value=scalar(f"SELECT convert_from(result_bytes,'UTF8') FROM risk.assessments WHERE payment_id='{payment}'",risk=True)
            return json.loads(value) if value else None

        def publish(topic,key,wire):
            code=("import json;from confluent_kafka import Producer;"
                "p=Producer({'bootstrap.servers':'kafka:19092','enable.idempotence':True,'acks':'all'});r=[];"
                f"p.produce({topic!r},key={key!r},value={wire!r},on_delivery=lambda e,m:r.append((e,m.partition(),m.offset())));"
                "assert p.flush(10)==0 and len(r)==1 and r[0][0] is None;print(json.dumps(r[0][1:]))")
            return json.loads(python(code))

        def consumed(topic,group,position):
            partition,offset=position
            def advanced():
                value=python("from confluent_kafka import Consumer,TopicPartition;"
                    f"c=Consumer({{'bootstrap.servers':'kafka:19092','group.id':{group!r},'enable.auto.commit':False}});"
                    f"print(c.committed([TopicPartition({topic!r},{partition})],timeout=5)[0].offset);c.close()")
                return int(value)>offset
            until(advanced)

        try:
            if args.backend_jar:
                jar=args.backend_jar.resolve();assert jar.is_file()
            else:
                build=folder/"backend"
                shutil.copytree(ROOT/"backend",build,ignore=shutil.ignore_patterns("target",".git",".env",".env.*","*.log"))
                cache=folder/"maven-repository"
                seed=os.environ.get("SECUREPAY_TEST_MAVEN_CACHE_SEED")
                if seed:shutil.copytree(Path(seed),cache)
                subprocess.run([str(build/"mvnw"),"-q",f"-Dmaven.repo.local={cache}","-DskipTests","package"],cwd=build,check=True,
                    stdout=subprocess.DEVNULL,stderr=subprocess.DEVNULL)
                jar=build/"target/securepay-0.0.1-SNAPSHOT.jar"
            compose("config","--quiet");compose("build","fraud-service")
            compose("up","-d","--wait","postgres","kafka","risk-postgres")
            assert scalar("SELECT current_database()") == "securepay_phase7_test"
            # This is the only database permitted to receive test policy/admin fixture writes.
            start_backend()
            admin=customer()
            sql(f"UPDATE users SET role='ADMIN' WHERE id='{admin['id']}'")
            credentials=admin["credentials"]
            code,login,_=request("POST","/api/auth/login",{k:credentials[k] for k in ("email","password")});assert code==200
            admin_token=login["accessToken"]
            source,destination=pair()
            transfer(source,destination,expected=503)
            assert scalar("SELECT count(*) FROM payments WHERE type='TRANSFER'")=="0"
            sql("BEGIN; INSERT INTO fraud_policies(policy_version,model_version,model_digest,low_risk_threshold,approved_at,enabled) "
                f"VALUES ('verified-rf-disposable-test','1.0.0',decode('{approved}','hex'),0.250000,clock_timestamp(),true); "
                "UPDATE transfer_execution_control SET mode='ASYNCHRONOUS',policy_version='verified-rf-disposable-test' WHERE singleton; COMMIT;")
            compose("up","-d","--wait","fraud-service");wait_ready()
            payment,key,body,_=transfer(source,destination);pid=payment["id"];terminal(source,pid)
            assert balance(source["account"])==Decimal("89.75") and balance(destination["account"])==Decimal("30.25")
            result=risk_result(pid);assert result["payload"]["outcome"]=="LOW_RISK"
            code,replay,headers=request("POST","/api/payments/transfers",body,source["token"],key)
            assert code==200 and replay["id"]==pid and headers.get("Idempotent-Replay")=="true"
            changed=dict(body,amount="10.26")
            assert request("POST","/api/payments/transfers",changed,source["token"],key)[0]==409
            req_bytes=scalar(f"SELECT convert_from(transport_bytes,'UTF8') FROM outbox_events WHERE payment_id='{pid}' AND event_type='PaymentRequested.v2'")
            consumed("securepay.payment-requests.v1",project,publish("securepay.payment-requests.v1",pid,req_bytes))
            stored_bytes=scalar(f"SELECT convert_from(result_bytes,'UTF8') FROM risk.assessments WHERE payment_id='{pid}'",risk=True)
            consumed("securepay.fraud-assessments.v1","securepay-fraud-results-v1",publish("securepay.fraud-assessments.v1",pid,stored_bytes))
            assert scalar(f"SELECT count(*) FROM ledger_journals WHERE payment_id='{pid}'")=="1"
            assert scalar(f"SELECT attempts FROM risk.requests WHERE payment_id='{pid}'",risk=True)=="1"
            scenarios.append("real low-risk posting; HTTP/request/assessment deduplication and conflicting key reuse")

            high_from,high_to=pair("1000.00","0.00")
            high,high_key,high_body,_=transfer(high_from,high_to,"1000.00");hid=high["id"]
            until(lambda:scalar(f"SELECT stage FROM transfer_workflows WHERE payment_id='{hid}'")=="REVIEW_REQUIRED")
            no_post(hid);assert risk_result(hid)["payload"]["outcome"]=="REVIEW_REQUIRED"
            assert balance(high_from["account"])==Decimal("1000.00") and balance(high_to["account"])==0
            assert request("POST","/api/payments/transfers",high_body,high_from["token"],high_key)[1]["status"]=="PENDING"
            scenarios.append("real high-risk review remains PENDING without journals")
            review_fixture={}
            if args.phase8:
                from types import SimpleNamespace
                from review_lifecycle import verify_reviews
                review_fixture=verify_reviews(SimpleNamespace(request=request,sql=sql,scalar=scalar,until=until,
                    customer=customer,pair=pair,transfer=transfer,fund=fund,status=status,terminal=terminal,no_post=no_post,
                    balance=balance,risk_result=risk_result,admin=admin,admin_token=admin_token,scenarios=scenarios,
                    kill_backend=kill_backend,start_backend=start_backend,publish=publish,consumed=consumed))

            # Both requests see the same pre-execution funds; the second must recheck after posting.
            compose("stop","fraud-service")
            concurrent_from,concurrent_to=pair()
            with ThreadPoolExecutor(max_workers=2) as executor:
                accepted=list(executor.map(lambda _:transfer(concurrent_from,concurrent_to,"60.00"),range(2)))
            for p,_,_,_ in accepted:no_post(p["id"])
            assert scalar("SELECT count(*) FROM transfer_assessments WHERE sender_balance_snapshot=100.00 AND payment_id IN ("+
                ",".join("'"+p["id"]+"'" for p,_,_,_ in accepted)+")")=="2"
            compose("start","fraud-service");wait_ready()
            until(lambda:sorted(status(concurrent_from,p["id"]) for p,_,_,_ in accepted)==["COMPLETED","REJECTED"])
            assert balance(concurrent_from["account"])==Decimal("40.00") and balance(concurrent_to["account"])==Decimal("80.00")
            assert scalar("SELECT failure_code FROM payments WHERE id IN ("+",".join("'"+p["id"]+"'" for p,_,_,_ in accepted)+") AND status='REJECTED'")=="INSUFFICIENT_FUNDS"
            for p,_,_,_ in accepted:assert risk_result(p["id"])["payload"]["outcome"]=="LOW_RISK"
            scenarios.append("scorer outage/restart; concurrent spending, immutable stale snapshots and fresh insufficient-funds rejection")

            # An invalid correlated assessment cannot post or bind a verdict.
            compose("stop","fraud-service")
            invalid_from,invalid_to=pair();pending,pending_key,pending_body,_=transfer(invalid_from,invalid_to);invalid_id=pending["id"]
            req=json.loads(scalar(f"SELECT convert_from(transport_bytes,'UTF8') FROM outbox_events WHERE payment_id='{invalid_id}' AND event_type='PaymentRequested.v2'"))
            bad=json.loads(stored_bytes)
            for field in ("paymentId","correlationId"):bad[field]=invalid_id
            bad["eventId"]=str(uuid4());bad["causationId"]=req["eventId"];bad["aggregateId"]=req["payload"]["assessmentId"]
            bad["occurredAt"]=req["occurredAt"]
            for field in ("assessmentId","assessmentGeneration","requestFingerprint","acceptedPaymentVersion","policyVersion"):
                bad["payload"][field]=req["payload"][field]
            bad["payload"]["modelDigest"]="0"*64
            consumed("securepay.fraud-assessments.v1","securepay-fraud-results-v1",publish("securepay.fraud-assessments.v1",invalid_id,json.dumps(bad)))
            no_post(invalid_id)
            assert scalar(f"SELECT outcome FROM consumer_inbox WHERE event_id='{bad['eventId']}'")=="QUARANTINED"
            assert scalar(f"SELECT count(*) FROM transfer_assessments WHERE payment_id='{invalid_id}' AND outcome IS NOT NULL")=="0"
            # Configuration rollback cannot undo the DB gate or synchronously post a replay.
            start_backend(False)
            replay=request("POST","/api/payments/transfers",pending_body,invalid_from["token"],pending_key)
            assert replay[0]==200 and replay[1]["status"]=="PENDING";no_post(invalid_id)
            transfer(invalid_from,invalid_to,key=str(uuid4()),expected=503)
            rollback=sql("UPDATE transfer_execution_control SET mode='SYNCHRONOUS',policy_version=NULL WHERE singleton",check=False)
            assert rollback.returncode!=0 and scalar("SELECT mode FROM transfer_execution_control")=="ASYNCHRONOUS"
            assert scalar(f"SELECT valid_transfer_assessment('{invalid_id}',true)")=="f"
            start_backend(True);compose("start","fraud-service");wait_ready();terminal(invalid_from,invalid_id)
            scenarios.append("invalid assessment quarantine and node-flag/database rollback bypass prevention")

            # Real broker outage: acceptance and funding stay durable; no unassessed posting.
            outage_from,outage_to=pair()
            compose("stop","kafka")
            outage,_,_,_=transfer(outage_from,outage_to);oid=outage["id"];no_post(oid)
            fund(outage_to["account"],"0.01")
            compose("up","-d","--wait","kafka")
            compose("restart","fraud-service");wait_ready();terminal(outage_from,oid)
            assert balance(outage_from["account"])==Decimal("89.75") and balance(outage_to["account"])==Decimal("30.26")
            scenarios.append("broker outage, synchronous funding compatibility and durable relay restart recovery")

            if args.browser:
                vite_log=open(folder/"vite.log","w")
                vite_env={**env,"BACKEND_PROXY_TARGET":api_url,"VITE_API_BASE_URL":"/api","SECUREPAY_VITE_CACHE_DIR":str(folder/"vite-cache")}
                vite=subprocess.Popen(["npm","run","dev","--","--port",str(vite_port),"--bypass-lock"],cwd=ROOT/"frontend",
                    env=vite_env,stdout=vite_log,stderr=vite_log,start_new_session=True);processes.append(vite)
                def vite_ready():
                    assert vite.poll() is None
                    try:return urllib.request.urlopen(f"http://127.0.0.1:{vite_port}",timeout=1).status==200
                    except OSError:return False
                until(vite_ready)
                worker=compose("ps","-q","fraud-service").stdout.strip()
                fixture={"baseURL":f"http://127.0.0.1:{vite_port}","project":project,"worker":worker,
                    "adminEmail":credentials["email"],"adminPassword":credentials["password"],**review_fixture}
                browser_env={**env,"SECUREPAY_ASYNC_E2E_FIXTURE":json.dumps(fixture)}
                browser=subprocess.Popen(["npm","exec","playwright","test","--","--config","playwright.async.config.ts", *( [] if args.phase8 else ["lifecycle.spec.ts"])],
                    cwd=ROOT/"frontend",env=browser_env,text=True,stdout=subprocess.PIPE,stderr=subprocess.STDOUT,
                    bufsize=1,start_new_session=True)
                processes.append(browser)
                import re
                for line in browser.stdout:
                    safe_output=line
                    for secret in (credentials["password"],review_fixture.get("secondAdminPassword","")):
                        if secret:safe_output=safe_output.replace(secret,"[REDACTED]")
                    safe_output=re.sub(r"Bearer [A-Za-z0-9_.-]+","Bearer [REDACTED]",safe_output)
                    safe_output=re.sub(r"(?:Browser-only-|Browser-)[a-f0-9-]+!","[test password redacted]",safe_output)
                    print(safe_output,end="",flush=True)
                if browser.wait():raise AssertionError("Async browser verification failed; see sanitized output")
                scenarios.append("real-browser pending, explicit retry, completed/rejected/review outcomes and private session handling")

            # Independent SQL invariants reused directly from the existing Java test helper.
            import re
            source=(ROOT/"backend/src/test/java/com/securepay/integration/EventDrivenIntegrityAssertions.java").read_text()
            checks=re.findall(r'checks.put\("([^"\n]+)","""(.*?)"""\);',source,re.S)
            assert len(checks)>=15
            for name,query in checks:assert scalar(query)=="0",name
            extra={
                "snapshot amount and financial precision":"SELECT count(*) FROM payments WHERE currency<>'EUR' OR scale(amount)>2 OR amount<=0",
                "snapshot content":"SELECT count(*) FROM outbox_events o JOIN transfer_assessments a ON a.id=o.assessment_id WHERE o.event_type='PaymentRequested.v2' AND ((o.payload->>'senderBalance')::numeric IS DISTINCT FROM a.sender_balance_snapshot OR (o.payload->>'recipientBalance')::numeric IS DISTINCT FROM a.recipient_balance_snapshot)",
                "real-model authority on every completed transfer":"SELECT count(*) FROM payments p JOIN transfer_assessments a ON a.payment_id=p.id WHERE p.status='COMPLETED' AND p.type='TRANSFER' AND (a.result_model_digest<>decode('"+approved+"','hex') OR NOT ((a.outcome='LOW_RISK' AND a.risk_score<0.25) OR (a.outcome='REVIEW_REQUIRED' AND valid_review_execution(p.id,false))))",
            }
            for name,query in extra.items():assert scalar(query)=="0",name
            def publication_drained():
                # Never hide poison/quarantine behind a generic timeout; print only safe grouped metadata.
                poisoned=scalar("SELECT coalesce(json_agg(t)::text,'[]') FROM (SELECT event_type,delivery_state,last_error_code,count(*) FROM outbox_events WHERE delivery_state='QUARANTINED' GROUP BY event_type,delivery_state,last_error_code)t")
                assert poisoned=="[]", "Unpublished quarantined outbox groups: "+poisoned
                return scalar("SELECT count(*) FROM outbox_events WHERE published_at IS NULL")=="0"
            until(publication_drained)
            assert scalar("SELECT count(*) FROM risk.outbox WHERE state<>'DELIVERED'",risk=True)=="0"
            transfers=int(scalar("SELECT count(*) FROM payments WHERE type='TRANSFER'"))
            assessments=int(scalar("SELECT count(*) FROM risk.assessments",risk=True))
            assert transfers==assessments
            if args.phase8:
                from review_lifecycle import verify_model_evidence
                verify_model_evidence(scalar)
            print(json.dumps({"status":"PASS","scenarios":scenarios,"reconciliation_checks":len(checks)+len(extra),
                "reconciliation_mismatches":0,"transfers":transfers,"durable_assessments":assessments,
                "payment_states":scalar("SELECT json_object_agg(status,n) FROM (SELECT status,count(*) n FROM payments GROUP BY status)t"),
                "journals":int(scalar("SELECT count(*) FROM ledger_journals")),"ledger_entries":int(scalar("SELECT count(*) FROM ledger_entries")),
                "outbox_events":int(scalar("SELECT count(*) FROM outbox_events")),
                "reviews":scalar("SELECT json_object_agg(status,n) FROM (SELECT status,count(*) n FROM fraud_reviews GROUP BY status)t"),
                "review_executions":scalar("SELECT json_object_agg(stage,n) FROM (SELECT stage,count(*) n FROM fraud_review_executions GROUP BY stage)t"),
                "audit_records":int(scalar("SELECT count(*) FROM audit_logs")),"model_digest":approved,
                "admission_enabled_only_in_disposable_environment":True}))
            assert hashlib.sha256(model.read_bytes()).hexdigest()==approved
            assert hashlib.sha256(metadata.read_bytes()).hexdigest()==original_metadata
        finally:
            for process in reversed(processes):
                if process.poll() is None:
                    if os.getpgid(process.pid)==process.pid:os.killpg(process.pid,signal.SIGTERM)
                    else:process.terminate()
                    try:process.wait(45)
                    except subprocess.TimeoutExpired:
                        if os.getpgid(process.pid)==process.pid:os.killpg(process.pid,signal.SIGKILL)
                        else:process.kill()
                        process.wait()
            compose("down","--volumes","--remove-orphans")
            subprocess.run(["docker","image","rm",project+":test"],capture_output=True,check=False)


if __name__ == "__main__":
    main()
