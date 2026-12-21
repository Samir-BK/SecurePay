"""One dynamically identified MLflow run; candidate registration in the chosen store."""
from contextlib import contextmanager
from pathlib import Path
import mlflow
import mlflow.sklearn
import numpy as np
from mlflow.models import infer_signature
from mlflow.tracking import MlflowClient
from .artifacts import write_json


@contextmanager
def experiment_run(config):
    # Do not redirect an existing caller-owned run to another tracking store.
    if mlflow.active_run() is not None:
        raise RuntimeError("Close the active MLflow run before starting this pipeline")
    previous_tracking = mlflow.get_tracking_uri()
    previous_registry = mlflow.get_registry_uri()
    root = Path(config.output_root).resolve()
    root.mkdir(parents=True, exist_ok=True)
    uri = config.tracking_uri or f"sqlite:///{(root / 'mlflow.db').as_posix()}"
    try:
        mlflow.set_tracking_uri(uri)
        mlflow.set_registry_uri(uri)
        client = MlflowClient(tracking_uri=uri, registry_uri=uri)
        experiment = client.get_experiment_by_name(config.experiment_name)
        if experiment is None:
            artifact_location = (root / "mlflow-artifacts").as_uri() if uri.startswith(("sqlite:", "file:")) else None
            experiment_id = client.create_experiment(config.experiment_name, artifact_location=artifact_location)
        else:
            experiment_id = experiment.experiment_id
        with mlflow.start_run(experiment_id=experiment_id, run_name="Reusable Random Forest training") as run:
            mlflow.set_tags({"dataset": "PaySim", "stage": "offline_training", "production_approval": "false"})
            yield run.info.run_id
    finally:
        mlflow.set_tracking_uri(previous_tracking)
        mlflow.set_registry_uri(previous_registry)


def log_selection(parameters, features, validation_metrics, threshold):
    mlflow.log_params({**parameters, "features": ", ".join(features), "calibration": "isotonic",
                       "calibration_cv": "TimeSeriesSplit(rows,5)", "calibration_ensemble": True,
                       "threshold": threshold, "threshold_rule": "validation zero FN; precision desc; review rate asc"})
    mlflow.log_metrics({"val_" + k: v for k, v in validation_metrics.items()})


def register_candidate(config, directory, model, input_example, expected_scores, threshold):
    directory = Path(directory)
    info = mlflow.sklearn.log_model(
        sk_model=model, name="fraud_model", serialization_format="cloudpickle",
        signature=infer_signature(input_example, model.predict_proba(input_example)), input_example=input_example,
        pyfunc_predict_fn="predict_proba", registered_model_name=config.registered_model_name,
        metadata={"model_version": config.model_version, "threshold": threshold, "calibration": "isotonic"},
    )
    client = MlflowClient()
    version = str(info.registered_model_version)
    # Verify the newly registered immutable version before moving candidate. Old versions remain intact.
    version_uri = f"models:/{config.registered_model_name}/{version}"
    reloaded = mlflow.sklearn.load_model(version_uri)
    np.testing.assert_allclose(expected_scores, reloaded.predict_proba(input_example)[:, 1], rtol=0, atol=1e-12)
    client.set_registered_model_alias(config.registered_model_name, "candidate", version)
    candidate_uri = f"models:/{config.registered_model_name}@candidate"
    aliased = mlflow.sklearn.load_model(candidate_uri)
    np.testing.assert_allclose(expected_scores, aliased.predict_proba(input_example)[:, 1], rtol=0, atol=1e-12)
    result = {"run_id": mlflow.active_run().info.run_id, "registered_model_name": config.registered_model_name,
              "registered_model_version": version, "model_uri": info.model_uri, "candidate_uri": candidate_uri}
    write_json(directory / "tracking.json", result)
    mlflow.log_artifact(str(directory / "tracking.json"))
    return result
