"""Disposable PostgreSQL + unchanged backend + Vite proxy auth/account/transfer smoke. Requires Docker/Java/Maven/Node."""
import base64
import sys
import hashlib
import shutil
import re
import json
import uuid
import os
from pathlib import Path
import secrets
import signal
import socket
import subprocess
import tempfile
import time
import urllib.request

frontend = Path(__file__).resolve().parents[1]
backend = frontend.parent / "backend"
name = "securepay-auth-smoke-" + secrets.token_hex(6)
processes = []

def run(args, **kwargs):
    return subprocess.run(args, check=True, capture_output=True, text=True, **kwargs).stdout.strip()

def port():
    with socket.socket() as sock:
        sock.bind(("127.0.0.1", 0))
        return sock.getsockname()[1]

def ready(url, process):
    for _ in range(120):
        if process.poll() is not None:
            raise RuntimeError("Isolated server exited; logs withheld to protect credentials")
        try:
            with urllib.request.urlopen(url, timeout=1) as response:
                if response.status == 200:
                    return
        except (OSError, TimeoutError):
            pass
        time.sleep(0.5)
    raise RuntimeError("Isolated server startup timed out")

with tempfile.TemporaryDirectory(prefix="securepay-auth-") as directory:
    try:
        # Never load repository .env files or reuse an existing database/container.
        build_backend = Path(directory) / "backend"
        shutil.copytree(backend, build_backend, ignore=shutil.ignore_patterns("target", ".git", ".env", ".env.*", "*.log", ".idea"))
        cache=Path(directory)/"maven-repository"
        seed=os.environ.get("SECUREPAY_TEST_MAVEN_CACHE_SEED")
        if seed:shutil.copytree(Path(seed),cache)
        run([str(build_backend / "mvnw"), "-q", f"-Dmaven.repo.local={cache}", "-DskipTests", "package"], cwd=build_backend)
        env = {key: value for key, value in os.environ.items()
               if not key.startswith(("SPRING_", "DB_", "JWT_", "AUTH_", "SECUREPAY_", "TRANSFER_", "FRAUD_", "OUTBOX_", "KAFKA_"))
               and key not in ("JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS")}
        vite_port = port()
        env.update(AUTH_COOKIE_SECURE="false", AUTH_ALLOWED_ORIGINS=f"http://127.0.0.1:{vite_port}", DB_HOST="127.0.0.1", DB_NAME="securepay_auth_smoke", DB_USERNAME="smoke",
                   DB_PASSWORD=secrets.token_urlsafe(24), JWT_SECRET=base64.b64encode(secrets.token_bytes(32)).decode(),
                   JWT_EXPIRATION_SECONDS="900" if "--review" in sys.argv else "60", SPRING_PROFILES_ACTIVE="", SPRING_CONFIG_LOCATION="classpath:/application.properties",
                   SECUREPAY_KAFKA_ENABLED="false",TRANSFER_ASYNC_ENABLED="false",FRAUD_CONSUMER_ENABLED="false",OUTBOX_PUBLISHER_ENABLED="false",
                   # Every fixture and browser shares one loopback peer; limiter behavior has dedicated backend tests.
                   API_AUTH_PER_MINUTE="10000",API_REQUESTS_PER_MINUTE="100000",API_SENSITIVE_PER_MINUTE="10000")
        run(["docker", "run", "--detach", "--rm", "--name", name, "-p", "127.0.0.1::5432",
             "-e", "POSTGRES_USER=smoke", "-e", "POSTGRES_DB=securepay_auth_smoke", "-e", "POSTGRES_PASSWORD", "postgres:17"],
            env={**env, "POSTGRES_PASSWORD": env["DB_PASSWORD"]})
        env["DB_PORT"] = run(["docker", "port", name, "5432/tcp"]).split(":")[-1]
        for _ in range(60):
            if subprocess.run(["docker", "exec", name, "pg_isready", "-U", "smoke"], capture_output=True).returncode == 0:
                break
            time.sleep(0.5)
        api_port = port()
        log = open(Path(directory) / "backend.log", "w")
        # Exercise the real early-startup secret loader; never leave credentials in repository files.
        api_env = dict(env)
        for secret_name in ("DB_PASSWORD", "JWT_SECRET"):
            secret_path = Path(directory) / (secret_name.lower() + ".secret")
            secret_path.write_text(api_env.pop(secret_name), encoding="utf-8")
            secret_path.chmod(0o600)
            api_env[secret_name + "_FILE"] = str(secret_path)
        api = subprocess.Popen(["java", "-jar", str(build_backend / "target/securepay-0.0.1-SNAPSHOT.jar"),
                                "--server.address=127.0.0.1", f"--server.port={api_port}"], cwd=directory, env=api_env, stdout=log, stderr=log, start_new_session=True)
        processes.append(api)
        ready(f"http://127.0.0.1:{api_port}/actuator/health", api)
        # All fixture mutations target only the new disposable database and backend.
        def fixture_request(method, path, body=None, token=None):
            headers = {"Content-Type": "application/json"}
            if path == "/api/auth/login":
                with urllib.request.urlopen(f"http://127.0.0.1:{api_port}/api/auth/csrf") as csrf_response:
                    csrf = json.loads(csrf_response.read())["token"]
                    headers.update({"X-CSRF-TOKEN": csrf, "Cookie": "securepay_csrf=" + csrf})
            if token:
                headers["Authorization"] = "Bearer " + token
            if path == "/api/admin/payments/funding":
                headers["Idempotency-Key"] = str(uuid.uuid4())
            request = urllib.request.Request(f"http://127.0.0.1:{api_port}" + path,
                                             data=json.dumps(body).encode() if body is not None else None,
                                             headers=headers, method=method)
            try:
                with urllib.request.urlopen(request, timeout=20) as response:
                    return json.loads(response.read())
            except urllib.error.HTTPError as error:
                raise RuntimeError(f"Isolated fixture request failed with HTTP {error.code}") from None
        def fixture_customer():
            credentials = {"firstName": "Transfer", "lastName": "Fixture", "email": str(uuid.uuid4()) + "@securepay.test", "password": secrets.token_urlsafe(24)}
            identity = fixture_request("POST", "/api/auth/register", credentials)
            return credentials, identity
        admin_input, admin = fixture_customer()
        admin_id = str(uuid.UUID(admin["id"]))
        run(["docker", "exec", name, "psql", "-U", "smoke", "-d", "securepay_auth_smoke", "-c",
             f"UPDATE users SET role = 'ADMIN' WHERE id = '{admin_id}';"])
        admin_token = fixture_request("POST", "/api/auth/login", {"email": admin_input["email"], "password": admin_input["password"]})["accessToken"]
        sender_input, sender = fixture_customer()
        recipient_input, recipient = fixture_customer()
        sender_token = fixture_request("POST", "/api/auth/login", {"email": sender_input["email"], "password": sender_input["password"]})["accessToken"]
        recipient_token = fixture_request("POST", "/api/auth/login", {"email": recipient_input["email"], "password": recipient_input["password"]})["accessToken"]
        source = fixture_request("POST", "/api/accounts", token=sender_token)
        destination = fixture_request("POST", "/api/accounts", token=recipient_token)
        funded = fixture_request("POST", "/api/admin/payments/funding", {"destinationAccountId": source["id"], "amount": 100}, admin_token)
        if funded["status"] != "COMPLETED":
            raise RuntimeError("Isolated transfer fixture funding failed")
        # Seed one durable PENDING intent for history reads only; it has no postings/outbox.
        pending_id = str(uuid.uuid4())
        sender_id = str(uuid.UUID(sender["id"]))
        source_id = str(uuid.UUID(source["id"]))
        destination_id = str(uuid.UUID(destination["id"]))
        fingerprint = hashlib.sha256(f"TRANSFER\n{sender_id}\n{source_id}\n{destination_id}\n1.23\nEUR".encode()).hexdigest()
        run(["docker", "exec", name, "psql", "-U", "smoke", "-d", "securepay_auth_smoke", "-c",
             f"INSERT INTO payments(id, initiated_by, type, source_account_id, destination_account_id, amount, idempotency_key, request_hash) VALUES ('{pending_id}', '{sender_id}', 'TRANSFER', '{source_id}', '{destination_id}', 1.23, '{uuid.uuid4()}', decode('{fingerprint}', 'hex'));" ])
        transfer_fixture = json.dumps({"senderToken": sender_token, "recipientToken": recipient_token,
                                       "pendingId": pending_id, "sourceId": source["id"], "destinationId": destination["id"]})
        # Funding fixtures use different customer accounts, so history assertions stay isolated.
        funding_input, funding_customer = fixture_customer()
        funding_customer_token = fixture_request("POST", "/api/auth/login", {"email": funding_input["email"], "password": funding_input["password"]})["accessToken"]
        funding_destination = fixture_request("POST", "/api/accounts", token=funding_customer_token)
        funding_frozen = fixture_request("POST", "/api/accounts", token=funding_customer_token)
        funding_destination_id = str(uuid.UUID(funding_destination["id"]))
        funding_frozen_id = str(uuid.UUID(funding_frozen["id"]))
        run(["docker", "exec", name, "psql", "-U", "smoke", "-d", "securepay_auth_smoke", "-c",
             f"UPDATE bank_accounts SET status = 'FROZEN' WHERE id = '{funding_frozen_id}';"])
        pending_funding_id, pending_funding_key = str(uuid.uuid4()), str(uuid.uuid4())
        pending_funding_hash = hashlib.sha256(f"SIMULATED_FUNDING\n{admin_id}\n{funding_destination_id}\n0.01\nEUR".encode()).hexdigest()
        run(["docker", "exec", name, "psql", "-U", "smoke", "-d", "securepay_auth_smoke", "-c",
             f"INSERT INTO payments(id, initiated_by, type, destination_account_id, amount, idempotency_key, request_hash) VALUES ('{pending_funding_id}', '{admin_id}', 'SIMULATED_FUNDING', '{funding_destination_id}', 0.01, '{pending_funding_key}', decode('{pending_funding_hash}', 'hex'));" ])
        funding_fixture = json.dumps({"adminToken": admin_token, "customerToken": funding_customer_token,
                                     "destinationId": funding_destination_id, "frozenId": funding_frozen_id,
                                     "pendingId": pending_funding_id, "pendingKey": pending_funding_key})
        proxy_env = {**os.environ, "BACKEND_PROXY_TARGET": f"http://127.0.0.1:{api_port}", "VITE_API_BASE_URL": "/api", "SECUREPAY_VITE_CACHE_DIR": str(Path(directory) / "vite-cache")}
        vite_log = open(Path(directory) / "vite.log", "w")
        # Vite 8 permits this independent proxy without stopping an existing developer server.
        vite = subprocess.Popen(["npm", "run", "dev", "--", "--port", str(vite_port), "--bypass-lock"], cwd=frontend, env=proxy_env, stdout=vite_log, stderr=vite_log, start_new_session=True)
        processes.append(vite)
        try:
            ready(f"http://127.0.0.1:{vite_port}", vite)
        except RuntimeError:
            vite_log.flush()
            diagnostic = (Path(directory) / "vite.log").read_text()
            reason = "port already in use" if "already in use" in diagnostic else "Vite startup error"
            if "Operation not permitted" in diagnostic or "EPERM" in diagnostic:
                reason = "Vite process permission error"
            if "MODULE_NOT_FOUND" in diagnostic or "Cannot find" in diagnostic:
                reason = "Vite dependency resolution error"
            raise RuntimeError(reason) from None
        result = subprocess.run(["npm", "run", "test:integration"], cwd=frontend,
                                env={**os.environ, "VITE_API_BASE_URL": f"http://127.0.0.1:{vite_port}/api", "SECUREPAY_TRANSFER_FIXTURE": transfer_fixture, "SECUREPAY_FUNDING_FIXTURE": funding_fixture}, capture_output=True, text=True)
        if result.returncode:
            # Report only test identities/status summaries; never dump credential-bearing Axios configs.
            clean = re.sub(r"\x1b\[[0-9;]*m", "", result.stdout + result.stderr)
            for line in clean.splitlines():
                if re.match(r"^\s*(FAIL\s+src/|Test Files|Tests\s|AxiosError: Request failed with status code)", line):
                    print(line, flush=True)
            raise RuntimeError("Real-backend auth/account/transfer test failed; detailed output withheld to avoid logging credentials")
        print(result.stdout)
        rows = run(["docker", "exec", name, "psql", "-U", "smoke", "-d", "securepay_auth_smoke", "-Atc",
                    "SELECT count(*) FROM users;"])
        print(f"Disposable database verified: {rows} test users; no development database accessed.")
        integrity = run(["docker", "exec", name, "psql", "-U", "smoke", "-d", "securepay_auth_smoke", "-Atc",
                         "SELECT count(*), count(*) FILTER (WHERE balance = 0 AND currency = 'EUR' AND status = 'ACTIVE'), (SELECT count(*) FROM ledger_accounts WHERE bank_account_id IS NOT NULL) FROM bank_accounts;"])
        if integrity != "7|3|7":
            raise RuntimeError("Disposable account/ledger consistency verification failed")
        print("Database verified: 7 customer ledger accounts; 3 ACTIVE accounts remain at zero plus 1 frozen zero-balance fixture.")
        def verify_sql(sql, expected):
            actual = run(["docker", "exec", name, "psql", "-U", "smoke", "-d", "securepay_auth_smoke", "-Atc", sql])
            if actual != expected:
                raise RuntimeError("Isolated financial integrity verification failed")
        verify_sql("SELECT balance FROM bank_accounts WHERE id = '" + str(uuid.UUID(source["id"])) + "';", "87.66")
        verify_sql("SELECT balance FROM bank_accounts WHERE id = '" + str(uuid.UUID(destination["id"])) + "';", "12.34")
        verify_sql("SELECT count(*) FILTER (WHERE status='COMPLETED'), count(*) FILTER (WHERE status='REJECTED'), count(*) FILTER (WHERE status='PENDING') FROM payments;", "4|2|1")
        verify_sql("SELECT (SELECT count(*) FROM ledger_journals), (SELECT count(*) FROM ledger_entries), (SELECT count(*) FROM outbox_events);", "4|8|6")
        verify_sql("SELECT count(*) FROM (SELECT journal_id FROM ledger_entries GROUP BY journal_id HAVING count(*) <> 2 OR sum(CASE WHEN side='DEBIT' THEN amount ELSE -amount END) <> 0) bad;", "0")
        verify_sql("SELECT count(*) FROM bank_accounts b WHERE b.balance <> (SELECT coalesce(sum(CASE WHEN e.side='CREDIT' THEN e.amount ELSE -e.amount END),0) FROM ledger_accounts a JOIN ledger_entries e ON e.ledger_account_id=a.id WHERE a.bank_account_id=b.id);", "0")
        verify_sql("SELECT count(*) FROM ledger_journals WHERE payment_id = '" + pending_id + "';", "0")
        verify_sql("SELECT count(*) FROM outbox_events WHERE payment_id = '" + pending_id + "';", "0")
        verify_sql("SELECT balance FROM bank_accounts WHERE id = '" + funding_destination_id + "';", "25.68")
        verify_sql("SELECT balance FROM bank_accounts WHERE id = '" + funding_frozen_id + "';", "0.00")
        print("Administrator funding verified: customer balance 25.68 EUR, frozen balance 0.00; successful replay and PENDING recovery posted once.")
        print("Transfers verified: balances 87.66 / 12.34; 4 balanced journals, 8 entries, 6 outbox events, 1 unposted PENDING transfer intent; no reconciliation mismatches.")
        if "--e2e" in sys.argv:
            browser_fixture = json.dumps({"baseURL": f"http://127.0.0.1:{vite_port}", "container": name,
                                          "adminEmail": admin_input["email"], "adminPassword": admin_input["password"]})
            browser_args = [arg for arg in sys.argv if arg.startswith(("--project=", "--grep="))]
            browser_process = subprocess.Popen(["npm", "run", "test:e2e", "--", *browser_args], cwd=frontend,
                                               env={**os.environ, "SECUREPAY_E2E_FIXTURE": browser_fixture}, stdout=subprocess.PIPE, stderr=subprocess.STDOUT, text=True, start_new_session=True)
            processes.append(browser_process)
            browser_stdout, _ = browser_process.communicate(timeout=950)
            # Browser artifacts/traces are disabled; only synthetic fixtures appear in assertions.
            browser_output = browser_stdout.replace(admin_input["password"], "[redacted]")
            browser_output = re.sub(r"Browser-only-[a-f0-9-]+!", "[synthetic password redacted]", browser_output)
            browser_output = re.sub(r"Bearer [A-Za-z0-9_.-]+", "Bearer [redacted]", browser_output)
            print(browser_output, flush=True)
            if browser_process.returncode:
                raise RuntimeError("Isolated browser suite failed")
            verify_sql("SELECT count(*) FROM (SELECT journal_id FROM ledger_entries GROUP BY journal_id HAVING count(*) <> 2 OR sum(CASE WHEN side='DEBIT' THEN amount ELSE -amount END) <> 0) bad;", "0")
            verify_sql("SELECT count(*) FROM bank_accounts b WHERE b.balance <> (SELECT coalesce(sum(CASE WHEN e.side='CREDIT' THEN e.amount ELSE -e.amount END),0) FROM ledger_accounts a JOIN ledger_entries e ON e.ledger_account_id=a.id WHERE a.bank_account_id=b.id);", "0")
            verify_sql("SELECT count(*) FROM payments p WHERE (p.status='COMPLETED') <> EXISTS(SELECT 1 FROM ledger_journals j WHERE j.payment_id=p.id);", "0")
            verify_sql("SELECT count(*) FROM payments p WHERE (p.status <> 'PENDING') <> EXISTS(SELECT 1 FROM outbox_events o WHERE o.payment_id=p.id);", "0")
            verify_sql("SELECT count(*) FROM payments p WHERE (SELECT count(*) FROM outbox_events o WHERE o.payment_id=p.id) <> CASE WHEN p.status='PENDING' THEN 0 ELSE 1 END;", "0")
            verify_sql("SELECT count(*) FROM outbox_events o JOIN payments p ON p.id=o.payment_id WHERE o.payload->>'paymentId' IS DISTINCT FROM p.id::text OR o.payload->>'status' IS DISTINCT FROM p.status OR (o.payload->>'amount')::numeric IS DISTINCT FROM p.amount OR o.payload->>'currency' IS DISTINCT FROM p.currency OR o.payload->>'type' IS DISTINCT FROM p.type OR o.payload->>'destinationAccountId' IS DISTINCT FROM p.destination_account_id::text OR o.payload->>'sourceAccountId' IS DISTINCT FROM p.source_account_id::text OR o.aggregate_version <> p.version OR o.event_type <> CASE WHEN p.status='COMPLETED' THEN 'PaymentCompleted.v1' ELSE 'PaymentRejected.v1' END;", "0")
            verify_sql("SELECT count(*) FROM (SELECT p.id FROM payments p JOIN ledger_journals j ON j.payment_id=p.id JOIN ledger_entries e ON e.journal_id=j.id GROUP BY p.id HAVING sum(e.amount) FILTER(WHERE e.side='DEBIT') <> p.amount OR sum(e.amount) FILTER(WHERE e.side='CREDIT') <> p.amount) bad;", "0")
            verify_sql("SELECT count(*) FROM (SELECT coalesce(sum(CASE WHEN e.side='DEBIT' THEN e.amount ELSE -e.amount END) FILTER(WHERE a.kind='SYSTEM_ASSET'),0) assets, coalesce(sum(CASE WHEN e.side='CREDIT' THEN e.amount ELSE -e.amount END) FILTER(WHERE a.kind='CUSTOMER_LIABILITY'),0) liabilities FROM ledger_entries e JOIN ledger_accounts a ON a.id=e.ledger_account_id) t WHERE assets <> liabilities;", "0")
            totals = run(["docker", "exec", name, "psql", "-U", "smoke", "-d", "securepay_auth_smoke", "-Atc",
                          "SELECT (SELECT count(*) FROM payments), (SELECT count(*) FROM ledger_journals), (SELECT count(*) FROM ledger_entries), (SELECT count(*) FROM outbox_events);"])
            print("Browser financial totals (payments|journals|entries|outbox): " + totals, flush=True)
            print("Browser database reconciliation: zero balance, journal, payment-state or outbox mismatches.", flush=True)
        if "--review" in sys.argv:
            # Public synthetic credentials only; never use these accounts outside this disposable DB.
            review_password = "Review-only-fixture-password-1234!"
            def review_user(email, admin_role=False):
                identity = fixture_request("POST", "/api/auth/register", {"firstName": "Accessibility", "lastName": "Review", "email": email, "password": review_password})
                if admin_role:
                    review_id = str(uuid.UUID(identity["id"]))
                    run(["docker", "exec", name, "psql", "-U", "smoke", "-d", "securepay_auth_smoke", "-c", f"UPDATE users SET role='ADMIN' WHERE id='{review_id}';"])
                return fixture_request("POST", "/api/auth/login", {"email": email, "password": review_password})["accessToken"]
            review_customer = review_user("review-customer@securepay.test")
            review_admin = review_user("review-admin@securepay.test", True)
            review_source = fixture_request("POST", "/api/accounts", token=review_customer)
            review_destination = fixture_request("POST", "/api/accounts", token=review_customer)
            review_payment = fixture_request("POST", "/api/admin/payments/funding", {"destinationAccountId": review_source["id"], "amount": 50}, review_admin)
            print(f"Browser review URL: http://127.0.0.1:{vite_port}", flush=True)
            print(f"Browser review account ID: {review_source['id']}; payment ID: {review_payment['id']}", flush=True)
            print("Disposable browser review is ready; interrupt this runner to clean it up.", flush=True)
            try:
                while True:
                    time.sleep(0.5)
            except KeyboardInterrupt:
                pass
    finally:
        for process in reversed(processes):
            if process.poll() is not None:
                continue
            os.killpg(process.pid, signal.SIGTERM)
            try:
                process.wait(timeout=15)
            except subprocess.TimeoutExpired:
                os.killpg(process.pid, signal.SIGKILL)
                process.wait()
        subprocess.run(["docker", "rm", "-f", name], capture_output=True)
