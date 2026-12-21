"""Read explicitly granted file secrets, then replace PID 1 with the selected command."""
import os
from pathlib import Path
import sys

SECRET_NAMES = ("FRAUD_DB_PASSWORD", "FRAUD_DB_MIGRATION_PASSWORD")


def load_secrets():
    for name in SECRET_NAMES:
        location = os.environ.get(name + "_FILE")
        if location:
            if name in os.environ:
                raise ValueError("Ambiguous secret configuration")
            value = Path(location).read_text().rstrip("\r\n")
            if not value or len(value) > 4096:
                raise ValueError("Invalid secret file")
            os.environ[name] = value


def main():
    try:
        load_secrets()
        if len(sys.argv) < 2:
            raise ValueError("Missing command")
    except Exception:
        print("Container configuration failed code=SECRET_CONFIGURATION_INVALID", file=sys.stderr)
        return 1
    os.execvp(sys.argv[1], sys.argv[1:])


if __name__ == "__main__":
    raise SystemExit(main())
