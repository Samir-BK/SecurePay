# SecurePay backend

The Spring Boot API that owns the money: accounts, transfers, the double-entry ledger,
authentication, and the fraud review workflow.

Java 21 · Spring Boot · Spring Security · JPA · Flyway · PostgreSQL · Kafka

[Back to the main README](../README.md)

## How it is built

```mermaid
flowchart TD
    Web[React app] -->|REST + JWT| C[controller: HTTP contracts]
    C --> S[service: business rules and transactions]
    S --> R[repository: persistence]
    R --> DB[(PostgreSQL)]
    S -.->|outbox rows| DB
    DB -.->|publisher| K{{Kafka}}
    K -.->|fraud results| L[event: validation and listener]
    L -.-> S
```

Solid lines are the request path. Dotted lines are the fraud flow, which is off by default.

## Life of a fraud-checked transfer

```mermaid
sequenceDiagram
    participant C as Customer
    participant API as Backend
    participant F as Fraud service
    participant A as Admin
    C->>API: POST /api/payments/transfers
    API->>API: Save PENDING payment and request event together
    API-->>C: 201 PENDING
    API->>F: PaymentRequested (Kafka)
    F-->>API: Assessment (Kafka)
    alt Low risk
        API->>API: Re-check eligibility and funds, then post
    else Review required
        A->>API: Approve or reject
        API->>API: Approve: re-check, then post. Reject: no money moves
    end
```

## Guarantees

- **Exact money:** `BigDecimal` only, EUR, no fractional cents.
- **Balanced ledger:** each completed payment has one immutable journal. The database blocks
  unbalanced or later additions.
- **No double spending:** idempotency keys, ordered row locks and bounded retries.
- **Fail closed:** a missing or failed assessment never approves a payment.
- **Own data only:** identity comes from the token, and ownership is checked on the server.

## API

| Endpoint | Who | Purpose |
| --- | --- | --- |
| `/api/auth/register`, `csrf`, `login`, `refresh`, `logout` | Public or session | Accounts and sessions |
| `/api/users/me` | Signed in | Current user |
| `/api/accounts`, `/api/accounts/{id}/transactions` | Customer | Accounts and history |
| `/api/payments`, `/api/payments/transfers` | Customer | Payments and transfers |
| `/api/admin/status` | Admin | Access check |
| `/api/admin/payments/funding`, `/api/admin/payments/{id}` | Admin | Add simulated money, inspect a payment |
| `/api/admin/fraud-reviews`, `/api/admin/audit-logs` | Admin | Reviews and audit |

## Folder layout

```text
src/main/java/com/securepay/
  controller/   HTTP endpoints
  service/      Business logic and transactions
  repository/   Database access
  entity/ dto/ mapper/ enums/
  event/        Kafka contracts, publisher and result listener
  security/ config/ exception/
src/main/resources/db/migration/   Flyway migrations (never edit an applied one)
src/test/                          Unit and Testcontainers integration tests
```

## Run and test

You need Java 21 and Docker. From the repository root:

```sh
cp .env.example .env        # first time only; then set DB_PASSWORD and JWT_SECRET (openssl rand -base64 32)
docker compose up -d postgres
set -a; . ./.env; set +a; export AUTH_COOKIE_SECURE=false
cd backend && ./mvnw spring-boot:run     # http://127.0.0.1:8080
```

```sh
./mvnw test                 # from backend/; Testcontainers needs Docker running
```

## Read more

- [Payment API](docs/payment-api.md) and [account management](docs/account-management.md)
- [Financial integrity review](docs/financial-integrity-review.md)
- [Event-driven architecture](../docs/event-driven-architecture.md)
- [Security architecture](../docs/security-architecture.md)
- [Fraud review decisions](../docs/fraud-review-decisions.md)
