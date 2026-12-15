# Phase 3: Account management

Implemented layers: Flyway migration, entity and enum, repositories, response DTO,
mapper, SecureRandom account number generator, service, controller, exception handling,
and unit/integration tests. Package-by-layer conventions remain in place.

## API and ownership

All account endpoints require `Authorization: Bearer <access-token>` and CUSTOMER
permission. Login is `POST /api/auth/login`; registration is `POST /api/auth/register`.
The JWT decoder verifies signature, issuer, audience, timestamps, and required claims.
The authentication converter checks the current database user, ACTIVE user status,
and agreement between the token role and current role on every authenticated request.
The service independently requires an ACTIVE CUSTOMER.

| Method | Path | Behavior |
| --- | --- | --- |
| POST | `/api/accounts` | No request body required. Returns 201, AccountResponse, and Location pointing to the new account. |
| GET | `/api/accounts` | Returns 200 and only the caller's accounts; an empty list is `[]`. |
| GET | `/api/accounts/{id}` | Returns 200 for an owned account. Missing and non-owned accounts both return 404 with `Account not found`. |

Owner UUIDs are extracted only from the authenticated JWT subject. Client query/body
owner IDs are not used. Creation does not bind a request DTO, so supplied body fields
are ignored, including balance, currency, and status. New accounts always start with
balance 0.00, currency EUR, and account status ACTIVE.

Responses contain only `id`, `accountNumber`, `currency`, `balance`, `status`,
`createdAt`, and `updatedAt`. They exclude the User entity, passwords, password hashes,
and internal version. Clients should use decimal arithmetic for monetary JSON values.

Errors handled by GlobalExceptionHandler use ErrorResponse (timestamp, status, error,
message, path, validationErrors). Malformed UUID parameters return structured 400;
missing/non-owned accounts return 404; service eligibility failures return 403;
exhausted number allocation returns 503. Missing/invalid JWTs and stale/deleted/inactive
identities return 401 through Spring Security. A valid ADMIN token receives 403.
Security-filter responses do not necessarily use ErrorResponse.

## Database schema

Flyway owns schema creation; Hibernate uses `ddl-auto=validate`. V1 remains unchanged.
V2 is `src/main/resources/db/migration/V2__create_bank_accounts_table.sql`.

| Column | Type | Rules |
| --- | --- | --- |
| id | UUID | Primary key, database UUID default; entity also generates UUIDs |
| user_id | UUID | NOT NULL, references users(id), ON DELETE RESTRICT |
| account_number | VARCHAR(20) | NOT NULL, UNIQUE, exactly 20 ASCII digits |
| currency | VARCHAR(3) | NOT NULL, default EUR, CHECK EUR only |
| balance | NUMERIC(19,2) | NOT NULL, default 0.00, nonnegative, NaN prohibited |
| status | VARCHAR(20) | NOT NULL, default ACTIVE; ACTIVE/FROZEN/CLOSED only |
| created_at | TIMESTAMPTZ | NOT NULL, default CURRENT_TIMESTAMP |
| updated_at | TIMESTAMPTZ | NOT NULL, default CURRENT_TIMESTAMP, >= created_at |
| version | BIGINT | NOT NULL, default 0, nonnegative |

One user can own multiple accounts. Primary-key and unique-number constraints create
indexes; `idx_bank_accounts_user_id` supports owner queries. Account numbers are internal
identifiers, not IBANs. Closed account numbers remain unique and are not recycled.
The schema itself does not enforce CUSTOMER role or active ownership; the service does.

BankAccount maps the owner as a lazy ManyToOne without cascading user changes/deletion.
Ownership, number, and currency are not updatable through entity mappings. Lifecycle
callbacks maintain timestamps for JPA writes; database defaults only apply at insertion.
Balances use BigDecimal. The setter rejects negative/overflow values and fractional
cents instead of rounding. PostgreSQL NUMERIC can round excess decimal places in direct
SQL writes, so callers bypassing the entity must enforce monetary input rules themselves.

## Transactions, retries, and concurrency

Account creation uses TransactionTemplate with REQUIRES_NEW for each attempt.
Each attempt locks and loads the owner with PESSIMISTIC_READ, checks eligibility,
generates 20 digits using SecureRandom, inserts with saveAndFlush, and maps the response.
The owner lock stays held until the attempt commits/rolls back. Creation waits for an
in-progress suspension/role update and checks its committed result, while concurrent
creations can share the owner lock.

Only SQLSTATE 23505 on `uk_bank_accounts_account_number` triggers another attempt.
The failed transaction is rolled back before retrying. Five total attempts are allowed;
exhaustion raises AccountCreationException (503). Other integrity errors are propagated.
The database unique constraint handles both accidental and simultaneous collisions.

BankAccount's Long @Version provides optimistic locking on JPA updates: stale updates
fail instead of overwriting a committed balance. Direct SQL writers must explicitly
maintain version checks and timestamps. Listing and retrieval use read-only transactions
and ownership-scoped repository queries.

## Verification

Run `./mvnw test` from backend with Java 21 and Docker available. AbstractIntegrationTest
starts PostgreSQL 17 and supplies temporary random JWT configuration. Flyway applies
V1 and V2; Hibernate validates entity mappings.

Full-suite verification on 2026-12-15: **103 tests; 0 failures, 0 errors, 0 skipped**.
Coverage includes persistence/defaults, precision, database constraints, lazy ownership,
optimistic locking, ownership isolation, real collision rollback/recovery and bounded
exhaustion, simultaneous number collisions, concurrent suspension/role changes, safe
response fields, malformed UUIDs, JWT rejection, and ADMIN/disabled/deleted/stale-role
access rejection. The eligibility race was reproduced before the fix with two failing
PostgreSQL regression cases, then verified with the locking fix.

## Known limitations and scope

- No funding, transfers, account status modification endpoints, or transaction ledger.
- Creation commits independently of caller transactions. Do not treat it as an atomic
  step within a larger transaction; callers holding a write lock on the same owner can
  block the nested creation transaction. REQUIRES_NEW also needs another pool connection
  when invoked inside a transaction.
- Owner locks may wait behind long-running updates; no application-specific lock timeout
  or deadlock retry policy is configured.
- Lists are unpaginated, and account creation has no quota, rate limit, or idempotency key.
  Repeating a successful POST creates another account.
- Revocation does not cancel a read request already past its eligibility check.
- Filter-level authentication errors retain Spring Security's response conventions;
  unexpected infrastructure failures do not have account-specific error mapping.
- Unit and integration tests verify behavior, not exhaustive production load, connection
  pool saturation, or every possible transaction interleaving.
