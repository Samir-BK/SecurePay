# SecurePay

[![CI](https://github.com/Samir-BK/SecurePay/actions/workflows/ci.yml/badge.svg?branch=main)](https://github.com/Samir-BK/SecurePay/actions/workflows/ci.yml?query=branch%3Amain)

**A simulated payment platform with machine-learning fraud detection and human review.**

**[Live demo](https://securepay.samirbk.dev)** · [Screenshots](#screenshots) · [How it works](#how-it-works) · [Run it locally](#run-it-locally)

Java · Spring Boot · React · TypeScript · Python · scikit-learn · Kafka · PostgreSQL · Docker · OpenShift

SecurePay is a full-stack portfolio project. Customers hold EUR accounts and send transfers;
a fraud model scores each one; risky payments wait for an administrator to approve or reject
them. No real money or banks are involved.

## Highlights

- **Money stays correct.** Double-entry ledger, exact decimal arithmetic, idempotent requests
  and database constraints that block unbalanced or duplicate postings, including under
  concurrent spending.
- **Fraud checks that fail safe.** A Random Forest model scores transfers. High-risk ones are
  held with no money moved, and a failed or missing score never approves a payment.
- **Reliable messaging.** Transactional outbox and Kafka with deduplication, bounded retries
  and recovery after crashes.
- **Security built in.** Short-lived tokens with rotating refresh sessions, role and ownership
  checks, rate limiting and an append-only audit trail.
- **Tested and shipped.** 1,605 automated tests (December 2026), CI with CodeQL and
  vulnerability scanning, versioned container images, and a deployment on CSC Rahti.

## Screenshots

All data is made up. The fraud screens come from a local setup running the real model;
[try it on the live demo](#live-demo).

| Customer: payment held for review | Admin: model assessment |
| --- | --- |
| ![Customer view of a payment held for review](docs/images/under-review.png) | ![Fraud probability compared with the decision threshold](docs/images/ml-assessment.png) |
| **Admin: approve or reject** | **Admin: audit trail** |
| ![Approve and reject controls](docs/images/review-decision.png) | ![Audit history of a review](docs/images/audit-log.png) |

<details>
<summary><b>More screenshots</b></summary>

| Customer dashboard | Completed transfer |
| --- | --- |
| ![Customer dashboard](docs/images/dashboard.png) | ![Completed transfer](docs/images/history.png) |
| **Review queue** | **Pending investigation** |
| ![Fraud review queue](docs/images/review-queue.png) | ![Investigation of a pending review](docs/images/review-pending.png) |
| **Rejected review** | |
| ![Rejected review with its justification](docs/images/review-rejected.png) | |

</details>

## How it works

```mermaid
flowchart LR
    UI[React web app] --> API[Spring Boot API]
    API --> DB[(PostgreSQL: ledger and audit)]
    API -->|payment to assess| Kafka{{Kafka}}
    Kafka --> Model[Python fraud model]
    Model -->|score| Kafka
    Kafka --> API
    Admin[Administrator] -->|approve or reject held payments| API
```

1. The API records the transfer as pending and queues it for assessment in the same
   database transaction.
2. The Python service scores it and sends the result back through Kafka.
3. Below the risk threshold, the API re-checks funds and posts it to the ledger.
4. At or above the threshold, it waits for an administrator. Every decision is audited.

## Live demo

**<https://securepay.samirbk.dev>** runs the whole system on CSC Rahti: web app, API,
PostgreSQL, Kafka and the fraud model.

### Try a transfer in a minute

1. Sign in with the shared demo customer:
   **`demo@example.com`** / **`Try-SecurePay-Demo-2026`**
2. Open **Transfers** and choose the account with the highest balance as the source.
3. Paste one of these IDs (not the source account's) as the recipient, enter a small amount
   and confirm:

   | Account | ID |
   | --- | --- |
   | A | `d1a61da2-4752-4e2d-97d0-06d1d0557e7a` |
   | B | `49db0bad-1791-431f-8e46-93b7c9b91573` |

4. Watch it go from processing to completed once the model has scored it, then check
   **Payments** and the account balances.

If you see *An earlier transfer is unresolved* (for example after reloading mid-transfer),
check **Payments** for the earlier result, then open the site in a new tab.

This login is public, so other visitors share its balance and history. The money is simulated.

- You can also register your own user. New accounts start at €0, because only the
  administrator can add simulated money. Use made-up details only.
- A transfer the model considers risky, such as one that empties an account, is held as
  **under review** and no money moves. Only the private administrator can approve or reject
  it; the screenshots show that side.

## Tech stack

| Area | Tools |
| --- | --- |
| Backend | Java 21, Spring Boot, Spring Security, JPA, Flyway, Maven |
| Frontend | React, TypeScript, Vite, Material UI, TanStack Query, Zod |
| Fraud detection | Python, FastAPI, scikit-learn, MLflow (training only) |
| Data and messaging | PostgreSQL 17, Apache Kafka |
| Delivery | Docker, GitHub Actions, Trivy, CodeQL, OpenShift, Prometheus, Grafana |
| Testing | JUnit, Testcontainers, Vitest, Playwright, pytest |

## Run it locally

You need Java 21, Node 24 and Docker.

```sh
cp .env.example .env        # first time only; then set DB_PASSWORD and JWT_SECRET (openssl rand -base64 32)
docker compose up -d postgres

# terminal 1: API on port 8080
set -a; . ./.env; set +a; export AUTH_COOKIE_SECURE=false
cd backend && ./mvnw spring-boot:run

# terminal 2: web app on http://127.0.0.1:5173
cd frontend && npm ci && npm run dev
```

This runs the core app. The fraud flow needs Kafka, the model service and an explicit opt-in;
see [container operations](docs/fraud-container-operations.md). To create an administrator,
see [administrator provisioning](docs/api-security-and-deployment.md#controlled-administrator-provisioning).

## Testing

| Suite | Tests |
| --- | --- |
| Backend (Java) | 736 |
| Frontend (React) | 391 |
| Fraud service (Python) | 334 |
| Browser end-to-end | 112 |
| Model pipeline and real HTTP | 32 |

Results of the last full run, recorded in the [Phase 9 report](docs/phase-9-completion.md).

## Limitations

- A learning project, not a certified or production-ready payment system.
- The model is trained on synthetic [PaySim](ml/README.md#results) data with known shortcuts, so its
  scores say nothing about real-world fraud.
- The demo has one instance of each service and no automatic database backups.

## Project layout

```text
backend/          Spring Boot API, database migrations and tests
frontend/         React web app, unit and browser tests
ai-service/       Python fraud scoring service
ml/               Model training pipeline and notebooks
infrastructure/   Containers, monitoring, security checks and Rahti manifests
docs/             Design notes, API contracts and test reports
```

## Documentation

Start with the part you care about:

| Component | What's inside |
| --- | --- |
| [Backend](backend/README.md) | API, ledger guarantees, transfer lifecycle |
| [Frontend](frontend/README.md) | Web app, pages, payment safety |
| [Fraud service](ai-service/README.md) | Model serving over Kafka, failure behavior |
| [Model training](ml/README.md) | Data, method, results and limits |
| [Infrastructure](infrastructure/README.md) | Deployment, CI, security gates, monitoring |

More detail:

- [Technical reference](docs/reference.md): API endpoints, settings, accounting guarantees
- [Event-driven design](docs/event-driven-architecture.md) and [fraud review](docs/fraud-review-architecture.md)
- [Security architecture](docs/security-architecture.md) and [authentication](docs/authentication-sessions.md)
- [Deployment on Rahti](docs/rahti-deployment.md)
- [Development plan](PLAN.md)

## AI-assisted development

This project was built with the help of AI coding assistants, OpenAI Codex and Claude Code,
for implementation, review, testing and documentation. I set the direction, made the
decisions and ran the deployment.
