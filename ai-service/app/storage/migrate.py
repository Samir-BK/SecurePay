"""Explicit, checksum-verified risk-only migrations; never run using application credentials."""
import hashlib
from pathlib import Path
import sys
import psycopg
from psycopg import sql
from .config import DatabaseSettings, MigrationCredentials

MIGRATIONS = Path(__file__).parent / "migrations"
FINANCIAL_TABLES = ["users", "bank_accounts", "payments", "ledger_accounts", "ledger_entries", "ledger_journals", "outbox_events"]


def verify_boundary(conn, settings, *, migration=False):
    row = conn.execute("""SELECT current_database(),current_user,rolsuper,rolcreatedb,rolcreaterole,rolbypassrls,rolreplication,
        EXISTS(SELECT 1 FROM pg_auth_members WHERE member=r.oid) FROM pg_roles r WHERE rolname=current_user""").fetchone()
    if row[0] != settings.database or any(row[2:]):
        raise ValueError("Risk database/role boundary rejected")
    if not migration and row[1] != settings.user:
        raise ValueError("Wrong risk runtime role")
    found = conn.execute("""SELECT count(*) FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace
        WHERE c.relname=ANY(%s) AND n.nspname NOT IN ('pg_catalog','information_schema')""", (FINANCIAL_TABLES,)).fetchone()[0]
    if found:
        raise ValueError("Financial tables are not a risk database")


def files():
    return sorted(MIGRATIONS.glob("V[0-9]*__*.sql"), key=lambda p:int(p.name.split("__")[0][1:]))


def verify_schema(conn, settings):
    verify_boundary(conn, settings)
    identity = conn.execute("SELECT service,runtime_role::text FROM risk.service_identity WHERE singleton").fetchone()
    if identity != ("securepay-risk-v1", settings.user):
        raise ValueError("Risk service identity mismatch")
    owner = conn.execute("SELECT pg_get_userbyid(nspowner) FROM pg_namespace WHERE nspname='risk'").fetchone()[0]
    if owner == settings.user:
        raise ValueError("Runtime must not own the schema")
    rows = conn.execute("SELECT version,name,sha256 FROM risk.schema_migrations ORDER BY version").fetchall()
    expected = [(int(p.name.split('__')[0][1:]), p.name, hashlib.sha256(p.read_bytes()).digest()) for p in files()]
    if rows != expected:
        raise ValueError("Risk schema version/checksum mismatch")


def migrate(settings: DatabaseSettings, credentials: MigrationCredentials):
    with psycopg.connect(**settings.connection_kwargs(migration_user=credentials.user,
                         migration_password=credentials.password.get_secret_value())) as conn:
        verify_boundary(conn, settings, migration=True)
        conn.execute("SELECT pg_advisory_xact_lock(793001)")
        exists = conn.execute("SELECT to_regnamespace('risk') IS NOT NULL").fetchone()[0]
        if exists:
            identity = conn.execute("SELECT service,runtime_role::text FROM risk.service_identity WHERE singleton").fetchone()
            if identity != ("securepay-risk-v1", settings.user):
                raise ValueError("Wrong risk schema")
            recorded = {v: (name, bytes(digest)) for v, name, digest in conn.execute(
                "SELECT version,name,sha256 FROM risk.schema_migrations")}
        else:
            tables = conn.execute("""SELECT count(*) FROM pg_class c JOIN pg_namespace n ON n.oid=c.relnamespace
                WHERE c.relkind IN ('r','p') AND n.nspname NOT IN ('pg_catalog','information_schema')""").fetchone()[0]
            if tables:
                raise ValueError("Initial risk migration requires an empty dedicated database")
            recorded = {}
        for path in files():
            number = int(path.name.split('__')[0][1:])
            digest = hashlib.sha256(path.read_bytes()).digest()
            if number in recorded:
                if recorded[number] != (path.name, digest):
                    raise ValueError("Applied risk migration must not change")
                continue
            if recorded and number < max(recorded):
                raise ValueError("Risk schema evolution must be forward-only")
            conn.execute(path.read_text(), prepare=False)
            if number == 1:
                conn.execute("INSERT INTO risk.service_identity(service,runtime_role) VALUES ('securepay-risk-v1',%s)", (settings.user,))
            conn.execute("INSERT INTO risk.schema_migrations(version,name,sha256) VALUES (%s,%s,%s)", (number, path.name, digest))
        if set(recorded) - {int(p.name.split('__')[0][1:]) for p in files()}:
            raise ValueError("Database is newer than this service")
        role = sql.Identifier(settings.user)
        conn.execute(sql.SQL("GRANT USAGE ON SCHEMA risk TO {}").format(role))
        conn.execute(sql.SQL("GRANT SELECT ON ALL TABLES IN SCHEMA risk TO {}").format(role))
        for table in ["input_identities", "requests", "assessments", "outbox"]:
            conn.execute(sql.SQL("GRANT INSERT ON risk.{} TO {}").format(sql.Identifier(table), role))
        for table in ["requests", "outbox"]:
            conn.execute(sql.SQL("GRANT UPDATE ON risk.{} TO {}").format(sql.Identifier(table), role))
        conn.execute("REVOKE ALL ON ALL FUNCTIONS IN SCHEMA risk FROM PUBLIC")


def main():
    try:
        migrate(DatabaseSettings.from_environment(), MigrationCredentials.from_environment())
    except Exception:
        print("Risk migration failed code=RISK_MIGRATION_FAILED", file=sys.stderr)
        return 1
    print("Risk schema migration complete")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
