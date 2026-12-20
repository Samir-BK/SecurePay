"""Inference has no registry/network dependency and concurrent calls retain their contract."""
from concurrent.futures import ThreadPoolExecutor
import subprocess
import sys

from securepay_fraud.predictor import Predictor
from securepay_fraud.schemas import Decision


def test_concurrent_predictions_share_one_loaded_model(bundle_factory):
    bundle = bundle_factory()
    predictor = Predictor(bundle)
    def predict(_):
        return predictor.predict({"amount": "1.00", "sender_balance": "0.00", "recipient_balance": "0.00"})
    with ThreadPoolExecutor(max_workers=4) as executor:
        results = list(executor.map(predict, range(16)))
    assert bundle.estimator.calls == 16
    assert all(result.outcome == Decision.REVIEW_REQUIRED for result in results)
    assert predictor.ready


def test_startup_with_mlflow_imports_and_network_blocked(artifact):
    script = '''
import importlib.abc
import socket
import sys

class NoMlflow(importlib.abc.MetaPathFinder):
    def find_spec(self, fullname, path=None, target=None):
        if fullname == "mlflow" or fullname.startswith("mlflow."):
            raise AssertionError("Runtime must not import MLflow")
sys.meta_path.insert(0, NoMlflow())
def no_network(*args, **kwargs):
    raise AssertionError("Runtime must not contact external services")
socket.create_connection = no_network
socket.socket.connect = no_network
from securepay_fraud.config import Settings
from securepay_fraud.model_loader import load_trusted_model
from securepay_fraud.predictor import Predictor
settings = Settings(model_path=sys.argv[1], metadata_path=sys.argv[2], expected_sha256=sys.argv[3], model_version="1.0.0")
predictor = Predictor(load_trusted_model(settings))
assert predictor.predict({"amount":"1.00", "sender_balance":"0.00", "recipient_balance":"0.00"}).risk_score >= 0
assert not any(name == "mlflow" or name.startswith("mlflow.") for name in sys.modules)
'''
    result = subprocess.run([sys.executable, "-c", script, str(artifact.model_path),
                             str(artifact.metadata_path), artifact.expected_sha256],
                            capture_output=True, text=True, timeout=30)
    assert result.returncode == 0, result.stderr
