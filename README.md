# SecurePay

An intelligent payment processing platform with machine learning-based fraud detection.

## Project Overview

SecurePay is a simulated financial platform designed to demonstrate secure payment processing, event-driven architecture, machine learning and modern full-stack software engineering.

## Technology Stack

- Frontend: React, TypeScript
- Backend: Java 21, Spring Boot
- Database: PostgreSQL
- Event Streaming: Apache Kafka
- Machine Learning: Python, Scikit-learn
- MLOps: MLflow
- DevOps: Docker, GitHub Actions

## Architecture

- Layered backend architecture
- REST APIs
- Event-driven communication
- Independent fraud detection service

## Project Status

Under active development. The backend implements registration, JWT login, user profiles,
role-based authorization, and Phase 3 account management. Funding, transfers, and account
status modification APIs are not implemented. The broader architecture above describes
the project direction, rather than a claim that every component is complete.

## Account Management

Active CUSTOMER users can create EUR accounts and list or retrieve their own accounts:

| Method | Endpoint | Success |
| --- | --- | --- |
| POST | `/api/accounts` | `201 Created`, account JSON, and a `Location` header; no body required |
| GET | `/api/accounts` | `200 OK`, account array (possibly empty) |
| GET | `/api/accounts/{id}` | `200 OK`, owned account JSON |

Send `Authorization: Bearer <access-token>` using a token obtained from
`POST /api/auth/login`. Ownership comes exclusively from the validated JWT subject.
New accounts have a zero balance, EUR currency, and ACTIVE status.

Flyway V2 creates `bank_accounts` with UUID ownership, unique 20-digit account numbers,
exact decimal balances, status constraints, timestamps, and optimistic locking.
Creation locks the owner row against concurrent eligibility changes and retries number
collisions in separate transactions, with five attempts at most.

See [the account module documentation](backend/docs/account-management.md) for the
schema, error responses, locking rules, regression coverage, and known limitations.

## Backend Tests

Requirements: Java 21 and a running Docker-compatible engine for PostgreSQL 17
Testcontainers. The Maven wrapper downloads dependencies as needed.

```sh
cd backend
./mvnw test
```

Latest verified full-suite result (2026-12-15): **103 tests, zero failures, zero errors,
zero skipped**. Integration tests apply Flyway V1 and V2 to temporary PostgreSQL
containers; they do not require the development database or a production JWT secret.

## Disclaimer

This project is intended for educational and demonstration purposes. It does not process real financial transactions.