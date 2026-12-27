# SecurePay infrastructure

Deployment manifests, container checks, security gates and monitoring.

Docker · OpenShift (CSC Rahti) · GitHub Actions · Trivy · CodeQL · Prometheus · Grafana

[Back to the main README](../README.md)

## Live deployment

```mermaid
flowchart LR
    U[Browser] -->|HTTPS| R[Rahti router]
    R --> W[Nginx + React]
    W --> API[Spring Boot]
    API --> DB[(PostgreSQL)]
    API <--> K{{Kafka}}
    K <--> F[Fraud service]
    F --> DB
```

One PostgreSQL server holds two separate databases, one for payments and one for the fraud
service. Monitoring is not part of the live deployment.
Full steps: [deploying on Rahti](../docs/rahti-deployment.md).

## Delivery pipeline

```mermaid
flowchart LR
    P[Push or pull request] --> T[Tests: backend, frontend, fraud, ML]
    P --> S[Security: CodeQL and Trivy]
    P --> C[Container checks]
    T --> G{All green on main?}
    S --> G
    C --> G
    G -->|yes| I[Publish images to GHCR]
```

Publishing is blocked by any secret, any critical finding, or any high finding that has a fix
or lacks a reviewed, time-limited exception. Deploying to Rahti is a manual step.

## Folder layout

| Path | Contents |
| --- | --- |
| `rahti/` | Manifests and scripts for the live demo |
| `security/` | Scan gate, pinned scanner and time-limited exceptions |
| `monitoring/` | Prometheus and Grafana images, dashboards and config |
| `tests/` | Contract tests for containers, monitoring and security gates |
| `verify-containers.py` | Builds the images and smoke-tests an isolated stack |
| `container.env.example` | Settings template for the local container stack |

## Check it locally

From the repository root, with Docker running:

```sh
python3.12 -m venv .venv && . .venv/bin/activate
pip install -r infrastructure/requirements-ci.txt
python -m unittest discover -s infrastructure/tests -v
python infrastructure/verify-containers.py --build --synthetic-model --monitoring
```

## Read more

- [Containers and CI](../docs/containers-and-ci.md)
- [Security scanning](../docs/security-scanning.md) and [current exceptions](../docs/security-exceptions.md)
- [Monitoring](../docs/monitoring-and-observability.md)
