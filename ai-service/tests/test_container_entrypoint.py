"""Container secret isolation and exec handoff; no Docker required."""
import pytest
from app import container_entrypoint as entry


@pytest.fixture(autouse=True)
def isolate_secret_environment(monkeypatch):
    for name in entry.SECRET_NAMES:
        monkeypatch.delenv(name, raising=False)
        monkeypatch.delenv(name + "_FILE", raising=False)


def test_reads_only_granted_secret_files(tmp_path, monkeypatch):
    secret = tmp_path / "secret"
    secret.write_text("private-test-value\n")
    monkeypatch.delenv("FRAUD_DB_PASSWORD", raising=False)
    monkeypatch.setenv("FRAUD_DB_PASSWORD_FILE", str(secret))
    entry.load_secrets()
    import os
    assert os.environ["FRAUD_DB_PASSWORD"] == "private-test-value"
    assert "FRAUD_DB_MIGRATION_PASSWORD" not in os.environ


@pytest.mark.parametrize("value", ["", "x" * 4097])
def test_rejects_empty_or_oversized_secret(tmp_path, monkeypatch, value):
    secret = tmp_path / "secret"
    secret.write_text(value)
    monkeypatch.delenv("FRAUD_DB_PASSWORD", raising=False)
    monkeypatch.setenv("FRAUD_DB_PASSWORD_FILE", str(secret))
    with pytest.raises(ValueError):
        entry.load_secrets()


def test_rejects_ambiguous_environment_and_file(tmp_path, monkeypatch):
    monkeypatch.setenv("FRAUD_DB_PASSWORD", "private-test-value")
    monkeypatch.setenv("FRAUD_DB_PASSWORD_FILE", str(tmp_path / "missing"))
    with pytest.raises(ValueError):
        entry.load_secrets()


def test_secret_error_is_sanitized(tmp_path, monkeypatch, capsys):
    monkeypatch.delenv("FRAUD_DB_PASSWORD", raising=False)
    monkeypatch.setenv("FRAUD_DB_PASSWORD_FILE", str(tmp_path / "private-path"))
    assert entry.main() == 1
    assert capsys.readouterr().err == "Container configuration failed code=SECRET_CONFIGURATION_INVALID\n"


def test_command_replaces_entrypoint(monkeypatch):
    monkeypatch.setattr(entry, "load_secrets", lambda: None)
    monkeypatch.setattr(entry.sys, "argv", ["entry", "python", "-m", "app.storage.migrate"])
    calls = []
    monkeypatch.setattr(entry.os, "execvp", lambda *args: calls.append(args))
    entry.main()
    assert calls == [("python", ["python", "-m", "app.storage.migrate"])]
