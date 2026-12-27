# SecurePay fraud service

A small internal Python service that scores transfers with a trained model. It reads requests
from Kafka and publishes a verdict. **It never moves money:** the backend decides what happens.

Python 3.12 · FastAPI · scikit-learn · confluent-kafka · PostgreSQL

[Back to the main README](../README.md) · [Model training](../ml/README.md)

## How it works

```mermaid
flowchart LR
    B[Backend] -->|payment requests| K{{Kafka}}
    K --> S[Fraud service]
    M[/Model file, checked by SHA-256/] --> S
    S -->|save result first| DB[(Risk database)]
    S -->|assessment| K
    K --> B
    S -.->|records it cannot process| D{{Dead-letter topic}}
```

The model uses three inputs: amount, sender balance and recipient balance. A score of
**0.25 or higher** means `REVIEW_REQUIRED`; lower means `LOW_RISK`.

## Safety choices

- **Only the expected model loads.** The file's SHA-256 must match before it is deserialized.
- **No guessing.** Bad input or a model error never becomes a "low risk" result.
- **Same answer on redelivery.** The first result is stored and reused.
- **Stops instead of skipping.** After a failure it reports unready and waits for an operator.
- **No public prediction API.** HTTP offers only `/health` and `/ready` (plus an optional,
  token-protected `/metrics`).

## Folder layout

```text
securepay_fraud/   Settings, model loading, prediction, event contracts, HTTP app
app/kafka/         Consumer, producer, retries
app/storage/       Risk database, migrations, operator commands
docker/            Container and end-to-end verification scripts
tests/             Unit and Kafka integration tests
```

## Run and test

```sh
cd ai-service
python3.12 -m venv .venv && . .venv/bin/activate
pip install -r requirements-dev.txt
python -m pytest -q                  # unit tests
python -m pytest -q -m integration   # real Kafka in Docker
```

To start it without Kafka, provide the model files (they are not in Git):

```sh
export FRAUD_MODEL_PATH=../ml/artifacts/fraud_model.joblib
export FRAUD_METADATA_PATH=../ml/artifacts/model_metadata.json
export FRAUD_EXPECTED_SHA256=d41ae85a1fd765b2e4381cac3f3610045e62d6fb0de452cb1b4e7864613be747
export FRAUD_MODEL_VERSION=1.0.0
python -m uvicorn securepay_fraud.main:app --port 8001
curl http://127.0.0.1:8001/ready
```

Joblib files can run code when loaded, so only use a model you trust.

## Limitations

The model learned from synthetic data, so its scores say nothing about real fraud. No load
testing has been done.

## Read more

- [Detailed reference](docs/reference.md): configuration, contracts, failure behavior
- [Kafka integration](../docs/python-kafka-integration.md)
- [Failure recovery](../docs/risk-failure-recovery.md)
- [Event contracts](../docs/payment-fraud-event-contracts.md)
