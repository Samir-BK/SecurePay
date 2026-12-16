"""Disposable PostgreSQL + unchanged backend + Vite proxy auth/account smoke. Requires Docker/Java/Maven/Node."""
import base64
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
        run([str(backend / "mvnw"), "-q", "-DskipTests", "package"], cwd=backend)
        env = {key: value for key, value in os.environ.items()
               if not key.startswith(("SPRING_", "DB_", "JWT_", "SECUREPAY_"))
               and key not in ("JAVA_TOOL_OPTIONS", "JDK_JAVA_OPTIONS", "_JAVA_OPTIONS")}
        env.update(DB_HOST="127.0.0.1", DB_NAME="securepay_auth_smoke", DB_USERNAME="smoke",
                   DB_PASSWORD=secrets.token_urlsafe(24), JWT_SECRET=base64.b64encode(secrets.token_bytes(32)).decode(),
                   JWT_EXPIRATION_SECONDS="60", SPRING_PROFILES_ACTIVE="", SPRING_CONFIG_LOCATION="classpath:/application.properties")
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
        api = subprocess.Popen(["java", "-jar", str(backend / "target/securepay-0.0.1-SNAPSHOT.jar"),
                                "--server.address=127.0.0.1", f"--server.port={api_port}"], cwd=directory, env=env, stdout=log, stderr=log, start_new_session=True)
        processes.append(api)
        ready(f"http://127.0.0.1:{api_port}/actuator/health", api)
        vite_port = port()
        proxy_env = {**os.environ, "BACKEND_PROXY_TARGET": f"http://127.0.0.1:{api_port}", "VITE_API_BASE_URL": "/api"}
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
                                env={**os.environ, "VITE_API_BASE_URL": f"http://127.0.0.1:{vite_port}/api"}, capture_output=True, text=True)
        if result.returncode:
            raise RuntimeError("Real-backend auth/account test failed; detailed output withheld to avoid logging credentials")
        print(result.stdout)
        rows = run(["docker", "exec", name, "psql", "-U", "smoke", "-d", "securepay_auth_smoke", "-Atc",
                    "SELECT count(*) FROM users;"])
        print(f"Disposable database verified: {rows} test users; no development database accessed.")
        integrity = run(["docker", "exec", name, "psql", "-U", "smoke", "-d", "securepay_auth_smoke", "-Atc",
                         "SELECT count(*), count(*) FILTER (WHERE balance = 0 AND currency = 'EUR' AND status = 'ACTIVE'), (SELECT count(*) FROM ledger_accounts WHERE bank_account_id IS NOT NULL) FROM bank_accounts;"])
        if integrity != "3|3|3":
            raise RuntimeError("Disposable account/ledger consistency verification failed")
        print("Database verified: 3 zero-balance EUR ACTIVE accounts, each with a customer ledger account.")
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
