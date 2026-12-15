# SecurePay

SecurePay is an educational, simulated financial platform. **Phase 4 backend payment
processing is complete.** It does not process real funds or connect to a real bank.

## Implemented backend

Java 21, Spring Boot, Spring Security/JWT, Spring Data JPA, Flyway, and PostgreSQL
provide registration/login, CUSTOMER/ADMIN authorization, user profiles, EUR accounts,
simulated administrator funding, customer transfers, and payment/transaction history.
The project retains its package-by-layer architecture: controllers, DTOs, mappers,
services, repositories, entities, and enums.

## REST endpoints

All protected routes use `Authorization: Bearer <access-token>`. Actor identity comes
only from the validated JWT, with current database eligibility checks.

| Method | Route | Access |
| --- | --- | --- |
| POST | `/api/auth/register` | Public registration |
| POST | `/api/auth/login` | Public login |
| GET | `/api/users/me` | Authenticated user |
| POST / GET | `/api/accounts` | Active CUSTOMER; create/list owned accounts |
| GET | `/api/accounts/{id}` | Owned account |
| POST | `/api/payments/transfers` | Active CUSTOMER owning source account |
| GET | `/api/payments/{id}` | CUSTOMER owning source or destination account |
| GET | `/api/payments` | Paginated, ownership-scoped payments |
| GET | `/api/accounts/{id}/transactions` | Paginated, owned ledger history |
| POST | `/api/admin/payments/funding` | Active ADMIN; simulated funding |
| GET | `/api/admin/payments/{id}` | Active ADMIN; payment inspection |
| GET | `/api/admin/status` | ADMIN access check |
| GET | `/actuator/health` | Public health status |

Financial POSTs require exactly one nonblank `Idempotency-Key` of at most 128 Java
string characters. Keys are scoped by actor and payment type. Matching requests reuse
the original payment; changed financial data returns 409. New resources return 201,
replays 200, with Location and Idempotent-Replay headers. A new REJECTED payment also
returns 201: clients must inspect status/failureCode to determine the financial result.

See [the payment API contract](backend/docs/payment-api.md) for request bodies,
validation, authorization, error responses, recovery, and response fields. History
pages default to 20 rows, cap at 100, and sort by createdAt then UUID descending.
Payment lists include intents/outcomes; transaction history contains only committed
ledger postings. Missing and non-owned customer resources return the same 404.

## Accounting and database guarantees

Flyway owns schema creation; Hibernate validates mappings. Existing migrations are
preserved: V1 creates users, V2 creates bank_accounts, and V3 adds payments,
ledger_accounts, ledger_journals, ledger_entries, and outbox_events. V3 safely
backfills zero-balance accounts and refuses nonzero legacy balances; those require a
separate, explicit opening-accounting migration. New account creation provisions its customer ledger atomically.

Money uses BigDecimal and database numeric constraints for exact cents, finite values,
positive payment amounts, nonnegative customer balances, and overflow protection.
Customer balances represent liabilities: credits increase them and debits reduce them.
A transfer debits the source liability and credits the destination liability.
Simulated funding debits SIMULATED_CLEARING_EUR (a system asset) and credits the customer
liability; this models accounting, not external cash settlement.

Database constraints and deferred triggers require one matching, balanced, two-line
journal per completed payment, no journal for pending/rejected payments, and equality
between customer balances and ledger credits minus debits. Journals and entries are
immutable, with no additions after the journal's creating transaction commits. Payment
identity and terminal states are immutable. Unique actor/type/key and payment/journal
constraints prevent duplicate requests and financial posting.

## Transactions and idempotent recovery

Acceptance commits a durable PENDING intent independently of posting. Posting locks
the payment, then shared user rows in PostgreSQL UUID order, then account rows in UUID
order. Transfer acceptance also orders shared account locks before foreign-key checks.
Posting atomically commits ledger lines, both applicable balances, payment completion,
and an outbox event. Business rejection is durable and has no financial journal.
Deadlock/serialization failures permit at most three total posting attempts.
Optimistic versions remain an additional JPA safeguard.

Infrastructure rollback leaves a recoverable intent. REST posting failures return a
safe 503 with payment Location/replay metadata; retry the identical request with the
same key. If a commit acknowledgement was lost, GET the payment to determine its actual
state. Acceptance failures before commit return 503 without a resource Location.
Outbox events are persisted atomically but are **not published** in Phase 4.

## Verification

Requirements: Java 21 and a running Docker-compatible engine. PostgreSQL 17
Testcontainers and the Maven wrapper provide isolated test infrastructure.

```sh
cd backend
./mvnw test
# Real TCP HTTP smoke only, with disposable PostgreSQL:
./mvnw -Dtest=FinancialHttpSmokeTest test
```

Full-suite verification on 2026-12-15: **298 tests passed; 0 failures, 0 errors,
0 skipped**. Coverage includes monetary bounds, migrations, constraints, ownership,
authorization/replay, concurrent duplicate and conflicting requests, simultaneous
spending, opposite-direction transfers, PENDING recovery, rollback/commit failures,
ledger reconciliation, pagination, and safe response fields.

The real HTTP smoke registers an administrator and two customers with generated
credentials, bootstraps admin privileges only in its disposable database, logs in,
creates accounts, funds EUR 100, and transfers EUR 25.30. It verifies replays,
insufficient funds, isolation and both histories. Final balances are EUR 74.70/25.30,
with 3 payments, 2 journals, 4 entries, 3 consistent outbox events and no reconciliation
violations. No development data or credentials are used.

## Documentation and technical debt

- [Account management](backend/docs/account-management.md)
- [Payment API contract](backend/docs/payment-api.md)
- [Financial integrity and HTTP review](backend/docs/financial-integrity-review.md)

PENDING recovery requires the original eligible actor; there is no recovery worker.
REQUIRES_NEW commits independently of caller transactions and needs careful lock/pool
composition. Application-specific lock timeouts, rate limits and quotas remain absent.
Database deployment still needs restricted runtime roles separate from schema owners.
Ledger reconciliation and deep exact-count offset pages may be costly at scale;
concurrent inserts can shift page boundaries. Fingerprint changes need backward
compatibility because no format version is stored. Filter-level security errors retain
Spring Security's format. Fee/split journals, reservations, reversals, account-status
modification APIs and public admin provisioning are not implemented.

## Future phases — not implemented

- **Kafka/event streaming:** outbox publishing, delivery monitoring and consumer deduplication.
- **Fraud detection:** Python/Scikit-learn models, decision workflow and MLflow/MLOps.
- **Frontend:** React/TypeScript customer and administrator interfaces.

These are roadmap items, not currently completed functionality. Phase 4 does not
provide real external payment settlement or production financial-service certification.
