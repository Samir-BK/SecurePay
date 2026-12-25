"""Disposable container smoke. Never loads .env, reuses volumes, deploys or publishes images.
CI uses --synthetic-model explicitly; default local validation uses the existing pinned model.
"""
import argparse
import base64
import hashlib
import http.cookiejar
import json
import os
from pathlib import Path
import secrets
import socket
import subprocess
import tempfile
import time
import urllib.error
import urllib.request
from decimal import Decimal

ROOT = Path(__file__).resolve().parents[1]
APPROVED_MODEL = "d41ae85a1fd765b2e4381cac3f3610045e62d6fb0de452cb1b4e7864613be747"

def free_port():
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        return sock.getsockname()[1]

def command(args, *, env=None, data=None, check=True, timeout=None):
    result = subprocess.run(args, env=env, input=data, capture_output=True, text=True, timeout=timeout)
    if check and result.returncode:
        # Compose config, child stderr and request payloads may include credentials.
        raise RuntimeError("Container verification command failed; detailed output withheld")
    return result

def until(check, timeout=180):
    end=time.monotonic()+timeout
    while time.monotonic()<end:
        try:
            if check(): return
        except (OSError,ValueError,urllib.error.URLError): pass
        time.sleep(.5)
    raise RuntimeError("Isolated container readiness timed out")

class Client:
    def __init__(self, base):
        self.base=base; self.token=None
        self.opener=urllib.request.build_opener(urllib.request.HTTPCookieProcessor(http.cookiejar.CookieJar()))
    def request(self, method, path, body=None, key=None):
        headers={"Content-Type":"application/json","Origin":self.base}
        if self.token: headers["Authorization"]="Bearer "+self.token
        if key: headers["Idempotency-Key"]=key
        if method=="POST" and path in ("/api/auth/login","/api/auth/refresh","/api/auth/logout"):
            code,csrf,_=self.request("GET","/api/auth/csrf"); assert code==200
            headers["X-CSRF-TOKEN"]=csrf["token"]
        request=urllib.request.Request(self.base+path,data=None if body is None else json.dumps(body).encode(),headers=headers,method=method)
        try: response=self.opener.open(request,timeout=20)
        except urllib.error.HTTPError as error: response=error
        with response:
            raw=response.read()
            payload=json.loads(raw,parse_float=Decimal) if raw and "application/json" in response.headers.get("Content-Type","") else raw
            return response.status,payload,response.headers
    def login(self, email, password):
        code,body,headers=self.request("POST","/api/auth/login",{"email":email,"password":password})
        assert code==200 and "HttpOnly" in str(headers.get_all("Set-Cookie"))
        self.token=body["accessToken"]

def main():
    parser=argparse.ArgumentParser();parser.add_argument("--build",action="store_true");parser.add_argument("--synthetic-model",action="store_true");parser.add_argument("--monitoring",action="store_true")
    args=parser.parse_args()
    suffix=secrets.token_hex(6); project="securepay-container-test-"+suffix
    backend=os.environ.get("BACKEND_IMAGE",project+"-backend:local")
    frontend=os.environ.get("FRONTEND_IMAGE",project+"-frontend:local")
    fraud=os.environ.get("FRAUD_IMAGE",project+"-fraud:local")
    env={key:value for key,value in os.environ.items() if not key.startswith(("COMPOSE_","DB_","JWT_","AUTH_","FRAUD_","FINANCIAL_","APP_","POSTGRES_","SPRING_","KAFKA_","API_","SERVER_"))}
    env.update(DB_NAME="securepay_test",DB_USERNAME="securepay_runtime",DB_PASSWORD="",APP_HTTP_PORT=str(free_port()),
        APP_POSTGRES_PORT=str(free_port()),BACKEND_IMAGE=backend,FRONTEND_IMAGE=frontend,FRAUD_IMAGE=fraud)
    if args.monitoring:
        env["GRAFANA_PORT"]=str(free_port());env["GRAFANA_IMAGE"]=project+"-grafana:monitoring-test"
        env["PROMETHEUS_IMAGE"]=project+"-prometheus:monitoring-test"
    fraud_name=project+"-risk"; negative_name=project+"-invalid"
    with tempfile.TemporaryDirectory(prefix="securepay-container-") as temporary:
        folder=Path(temporary)
        for name,value in {"FINANCIAL_ADMIN_PASSWORD_FILE":secrets.token_urlsafe(32),"FINANCIAL_RUNTIME_PASSWORD_FILE":secrets.token_urlsafe(32),
                "FINANCIAL_MIGRATION_PASSWORD_FILE":secrets.token_urlsafe(32),"JWT_SIGNING_SECRET_FILE":base64.b64encode(secrets.token_bytes(32)).decode()}.items():
            path=folder/name;path.write_text(value);path.chmod(0o644)
            # Parent is 0700; bind-secret readers inside non-root containers need file read permission.
            env[name]=str(path)
        if args.monitoring:
            for name in ("METRICS_SCRAPE_TOKEN_FILE","GRAFANA_ADMIN_PASSWORD_FILE"):
                path=folder/name;path.write_text(secrets.token_urlsafe(32));path.chmod(0o644);env[name]=str(path)
        base=["docker","compose","--env-file","/dev/null","-p",project,"-f",str(ROOT/"compose.yaml"),"-f",str(ROOT/"compose.container.yaml")]
        if args.monitoring:base += ["-f",str(ROOT/"compose.monitoring.yaml"),"--profile","monitoring"]
        def compose(*items,check=True,data=None):return command(base+list(items),env=env,check=check,data=data)
        def sql(query):return compose("exec","-T","postgres","psql","-U","postgres","-d",env["DB_NAME"],"-Atc",query).stdout.strip()
        try:
            config=json.loads(compose("config","--format","json").stdout)
            assert "DB_MIGRATION_PASSWORD_FILE" not in config["services"]["backend"]["environment"]
            assert config["services"]["backend"]["environment"]["TRANSFER_ASYNC_ENABLED"]=="false"
            if args.build:
                for context,image in (("backend",backend),("frontend",frontend),("ai-service",fraud)):
                    print("Building "+context+" image",flush=True)
                    command(["docker","build","-t",image,str(ROOT/context)],env=env)
            print("Starting isolated PostgreSQL, migrator, backend and frontend",flush=True)
            compose("up","-d","--wait","--wait-timeout","240","frontend")
            if args.monitoring:
                compose("build","prometheus","grafana")
                compose("up","-d","--wait","--wait-timeout","180","prometheus","grafana")
            for service in ("backend","frontend"):
                container=compose("ps","-q",service).stdout.strip()
                details=json.loads(command(["docker","inspect",container]).stdout)[0]
                assert details["Config"]["User"].split(":")[0] not in ("","0","root")
                assert details["HostConfig"]["ReadonlyRootfs"] and "ALL" in details["HostConfig"]["CapDrop"]
                assert details["State"]["Health"]["Status"]=="healthy"
            base_url="http://127.0.0.1:"+env["APP_HTTP_PORT"]
            anonymous=Client("http://127.0.0.1:"+env["APP_HTTP_PORT"])
            code,page,headers=anonymous.request("GET","/payments/deep-link")
            assert code==200 and b'<div id="root">' in page and headers.get("Content-Security-Policy")
            assert anonymous.request("GET","/actuator/health")[0]==404
            assert anonymous.request("GET","/api/not-an-endpoint")[0] in (401,403,404)
            admin_password=secrets.token_urlsafe(24)
            admin_input=dict(firstName="Container",lastName="Admin",email=suffix+"@admin.example.test",password=admin_password,reason="Disposable container smoke verification")
            compose("run","--rm","-T","migrate","provision-admin",data=json.dumps(admin_input))
            admin=Client("http://127.0.0.1:"+env["APP_HTTP_PORT"]);admin.login(admin_input["email"],admin_password)
            customers=[]
            for index in range(2):
                client=Client("http://127.0.0.1:"+env["APP_HTTP_PORT"]);password=secrets.token_urlsafe(24);email=f"{suffix}-{index}@customer.example.test"
                assert client.request("POST","/api/auth/register",dict(firstName="Container",lastName="Customer",email=email,password=password))[0]==201
                client.login(email,password)
                code,account,_=client.request("POST","/api/accounts");assert code==201
                customers.append((client,account["id"]))
            sender,source=customers[0];recipient,destination=customers[1]
            code,payment,_=admin.request("POST","/api/admin/payments/funding",dict(destinationAccountId=source,amount="10.25"),suffix+"-fund")
            assert code==201 and payment["status"]=="COMPLETED", f"Financial smoke failed: HTTP {code}, status {payment.get('status')}, code {payment.get('failureCode')}"
            transfer=dict(sourceAccountId=source,destinationAccountId=destination,amount="2.00")
            code,payment,_=sender.request("POST","/api/payments/transfers",transfer,suffix+"-transfer")
            assert code==201 and payment["status"]=="COMPLETED", f"Financial smoke failed: HTTP {code}, status {payment.get('status')}, code {payment.get('failureCode')}"
            code,replayed,_=sender.request("POST","/api/payments/transfers",transfer,suffix+"-transfer")
            assert code==200 and replayed["id"]==payment["id"]
            assert sender.request("GET","/api/accounts/"+source)[1]["balance"]==Decimal("8.25")
            assert recipient.request("GET","/api/accounts/"+destination)[1]["balance"]==Decimal("2.00")
            assert recipient.request("GET","/api/accounts/"+source)[0]==404
            assert sender.request("GET","/api/payments")[0]==200
            assert sender.request("GET","/api/accounts/"+source+"/transactions")[1]["totalElements"]==2
            assert sender.request("POST","/api/auth/refresh")[0]==200
            assert sender.request("POST","/api/auth/logout")[0]==204
            assert sender.request("GET","/api/accounts")[0]==401
            assert sql("SELECT (SELECT count(*) FROM ledger_journals),(SELECT count(*) FROM ledger_entries),(SELECT count(*) FROM outbox_events),(SELECT mode FROM transfer_execution_control);")=="2|4|2|SYNCHRONOUS"
            assert sql("SELECT count(*) FROM bank_accounts b WHERE b.balance<>(SELECT coalesce(sum(CASE WHEN e.side='CREDIT' THEN e.amount ELSE -e.amount END),0) FROM ledger_accounts a JOIN ledger_entries e ON e.ledger_account_id=a.id WHERE a.bank_account_id=b.id);")=="0"
            assert sql("SELECT count(*) FROM (SELECT journal_id FROM ledger_entries GROUP BY journal_id HAVING count(*)<>2 OR sum(CASE WHEN side='DEBIT' THEN amount ELSE -amount END)<>0) bad;")=="0"
            print("HTTP/session/proxy/financial smoke passed; 2 balanced journals, 4 entries, 2 outbox events; zero discrepancies",flush=True)
            if args.synthetic_model:
                fixtures=folder/"fixture";fixtures.mkdir();fixtures.chmod(0o777)
                script="""import hashlib,json,joblib,numpy as np,pandas as pd
from sklearn.ensemble import RandomForestClassifier
from sklearn.calibration import CalibratedClassifierCV
features=['amount','sender_balance','recipient_balance']
x=pd.DataFrame(np.random.default_rng(42).uniform(0,100,(40,3)),columns=features)
y=(x.amount>50).astype(int)
m=CalibratedClassifierCV(RandomForestClassifier(n_estimators=5,random_state=42,n_jobs=1),method='isotonic',cv=2,ensemble=True).fit(x,y)
joblib.dump(m,'/fixture/model.joblib')
open('/fixture/metadata.json','w').write(json.dumps(dict(model_version='1.0.0',features=features,positive_class=1,threshold=.25,algorithm='Random Forest',calibration='isotonic',sklearn_version='1.10.0')))
"""
                command(["docker","run","--rm","--network","none","--read-only","--tmpfs","/tmp:size=32m","--cap-drop","ALL","--security-opt","no-new-privileges:true","-v",str(fixtures)+":/fixture","--entrypoint","python",fraud,"-c",script])
                model=fixtures/"model.joblib";metadata=fixtures/"metadata.json"
            else:
                model=ROOT/"ml/artifacts/fraud_model.joblib";metadata=ROOT/"ml/artifacts/model_metadata.json"
                assert hashlib.sha256(model.read_bytes()).hexdigest()==APPROVED_MODEL
            model_hash=hashlib.sha256(model.read_bytes()).hexdigest();metadata_hash=hashlib.sha256(metadata.read_bytes()).hexdigest()
            fraud_port=free_port()
            command(["docker","run","-d","--name",fraud_name,"--read-only","--tmpfs","/tmp:size=64m","--cap-drop","ALL","--security-opt","no-new-privileges:true",
                "-p",f"127.0.0.1:{fraud_port}:8000","-v",str(model)+":/models/model.joblib:ro","-v",str(metadata)+":/models/metadata.json:ro",
                "-e","FRAUD_KAFKA_ENABLED=false","-e","FRAUD_MODEL_PATH=/models/model.joblib","-e","FRAUD_METADATA_PATH=/models/metadata.json",
                "-e","FRAUD_EXPECTED_SHA256="+model_hash,"-e","FRAUD_EXPECTED_METADATA_SHA256="+metadata_hash,"-e","FRAUD_MODEL_VERSION=1.0.0",
                *(["--network",project+"_default","-e","FRAUD_METRICS_ENABLED=true",
                   "-e","METRICS_SCRAPE_TOKEN_FILE=/run/secrets/metrics-token","-v",env["METRICS_SCRAPE_TOKEN_FILE"]+":/run/secrets/metrics-token:ro"] if args.monitoring else []),fraud])
            if args.monitoring:command(["docker","network","connect","--alias","fraud-service",project+"_monitoring",fraud_name])
            until(lambda:urllib.request.urlopen(f"http://127.0.0.1:{fraud_port}/health",timeout=2).status==200)
            assert Client(f"http://127.0.0.1:{fraud_port}").request("GET","/ready")[0]==200
            footprint="""import os,pathlib,subprocess,locale,importlib.util
assert os.getuid()==10001 and os.environ['LC_ALL']=='C.UTF-8'
assert importlib.util.find_spec('pip') is None
assert not pathlib.Path('/usr/lib/systemd/systemd-homed').exists()
assert subprocess.run(['perl','-MArchive::Tar','-e','1'],capture_output=True).returncode!=0
assert not pathlib.Path('/usr/lib/locale/yi_US').exists()
try:locale.setlocale(locale.LC_CTYPE,'yi_US.CP1255')
except locale.Error:pass
else:raise AssertionError('Affected locale unexpectedly present')
"""
            command(['docker','exec',fraud_name,'python','-c',footprint])
            negative_port=free_port()
            command(["docker","run","-d","--name",negative_name,"-p",f"127.0.0.1:{negative_port}:8000",
                "--read-only","--tmpfs","/tmp:size=32m","--cap-drop","ALL","--security-opt","no-new-privileges:true",
                "-e","FRAUD_KAFKA_ENABLED=false",fraud])
            # The existing service stays live for diagnostics but must remain unready without a trusted model.
            until(lambda:urllib.request.urlopen(f"http://127.0.0.1:{negative_port}/health",timeout=2).status==200)
            assert Client(f"http://127.0.0.1:{negative_port}").request("GET","/ready")[0]==503
            assert hashlib.sha256(model.read_bytes()).hexdigest()==model_hash
            assert hashlib.sha256(metadata.read_bytes()).hexdigest()==metadata_hash
            print("Fraud image readiness and fail-closed missing-model startup passed; mounted artifacts unchanged",flush=True)
            if args.monitoring:
                from urllib.parse import quote
                grafana="http://127.0.0.1:"+env["GRAFANA_PORT"]
                auth=base64.b64encode(("monitor:"+Path(env["GRAFANA_ADMIN_PASSWORD_FILE"]).read_text()).encode()).decode()
                def admin_get(path):
                    request=urllib.request.Request(grafana+path,headers={"Authorization":"Basic "+auth})
                    with urllib.request.urlopen(request,timeout=10) as response:return json.load(response)
                def query(expression):
                    return admin_get("/api/datasources/proxy/uid/securepay-prometheus/api/v1/query?query="+quote(expression,safe=""))["data"]["result"]
                until(lambda:len(query('up{job=~"securepay-backend|securepay-fraud"}'))==2 and all(row['value'][1]=='1' for row in query('up{job=~"securepay-backend|securepay-fraud"}')),timeout=90)
                until(lambda:query('sum(securepay_payments_records{state="completed"})')[0]['value'][1]=='2',timeout=45)
                assert query('securepay_fraud_ready')[0]['value'][1]=='1'
                # The proxy queries above bypass the datasource plugin; dashboards do not. Prove its backend runs.
                assert admin_get('/api/datasources/uid/securepay-prometheus/health')['status']=='OK'
                dashboards=admin_get('/api/search?type=dash-db')
                assert {d['uid'] for d in dashboards}=={'securepay-system','securepay-payments','securepay-fraud'}
                for dashboard in dashboards:
                    data=admin_get('/api/dashboards/uid/'+dashboard['uid'])['dashboard']
                    assert data['panels'] and all(panel['datasource']['uid']=='securepay-prometheus' for panel in data['panels'])
                assert Client(f"http://127.0.0.1:{fraud_port}").request('GET','/metrics')[0]==401
                probe="""import urllib.request,urllib.error
from pathlib import Path
token=Path('/run/secrets/metrics-token').read_text()
for path,expected in [('/actuator/prometheus',200),('/api/accounts',401)]:
 req=urllib.request.Request('http://backend:8080'+path,headers={'Authorization':'Bearer '+token})
 try:r=urllib.request.urlopen(req,timeout=5)
 except urllib.error.HTTPError as error:r=error
 assert r.status==expected
"""
                command(['docker','exec',fraud_name,'python','-c',probe])
                assert Client("http://127.0.0.1:"+env["APP_HTTP_PORT"]).request('GET','/actuator/prometheus')[0]==404
                print('Monitoring smoke passed: both scrape targets up, three provisioned dashboards, committed payment counts and credential isolation verified',flush=True)

        except Exception:
            logs=compose("logs","--no-color","--tail","100","backend",check=False).stdout
            if "permission denied for table bank_accounts" in logs:
                print("Backend confirmed bank_accounts permission denial",flush=True)
            raise
        finally:
            command(["docker","rm","-f",fraud_name,negative_name],check=False)
            compose("down","--volumes","--remove-orphans",check=False)

if __name__=="__main__": main()
