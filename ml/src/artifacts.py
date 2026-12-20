"""Write new run directories, never overwrite notebook artifacts; verify reloaded outputs."""
from datetime import datetime, timezone
import hashlib
import json
from pathlib import Path
from uuid import uuid4
import joblib
import numpy as np


def sha256(path):
    digest = hashlib.sha256()
    with Path(path).open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            digest.update(chunk)
    return digest.hexdigest()


def write_json(path, value):
    with Path(path).open("x", encoding="utf-8") as stream:
        json.dump(value, stream, indent=2, allow_nan=False)
        stream.write("\n")


def create_run_directory(root):
    root = Path(root).resolve()
    root.mkdir(parents=True, exist_ok=True)
    directory = root / (datetime.now(timezone.utc).strftime("%Y%m%dT%H%M%SZ_") + uuid4().hex[:12])
    directory.mkdir(exist_ok=False)
    return directory


def export_artifacts(directory, model, metadata, threshold_table, features, expected_scores):
    path = Path(directory) / "fraud_model.joblib"
    if path.exists():
        raise FileExistsError("Refusing to overwrite an existing model")
    # Only self-produced/trusted joblib artifacts are deserialized.
    joblib.dump(model, path)
    restored = joblib.load(path)
    np.testing.assert_array_equal(expected_scores, restored.predict_proba(features)[:, 1])
    metadata = {**metadata, "model_sha256": sha256(path)}
    write_json(Path(directory) / "model_metadata.json", metadata)
    threshold_table.to_csv(Path(directory) / "validation_thresholds.csv", index=False)
    return metadata
