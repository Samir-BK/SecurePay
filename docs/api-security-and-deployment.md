# Phase 9.3 — API security and controlled deployment

This milestone adds local process budgets, bounded/strict requests, sanitized auth errors,
offline administration and migration commands, explicit runtime grants and deployment checks.
No external rate service, secret store, gateway or new broker is required. Financial posting,
original-key recovery, review decisions and fraud gates are unchanged. Async admission remains off.

## API boundary

The default fixed windows are 60 seconds, measured with a monotonic clock:

| Setting                    | Default | Scope                                                                         |
| -------------------------- | ------- | ----------------------------------------------------------------------------- |
| `API_AUTH_PER_MINUTE`      | 20      | Authentication POSTs per socket peer, including register/login/refresh/logout |
| `API_REQUESTS_PER_MINUTE`  | 300     | All `/api/` requests per socket peer, except CORS preflight                   |
| `API_SENSITIVE_PER_MINUTE` | 60      | All authenticated POSTs and admin reads per JWT actor, across peer addresses  |

Limits are positive and cannot disable protection. The shared key map is bounded to 10,000
entries; only expired windows are reclaimed. Saturation rejects new identities rather than
resetting existing budgets. A 429 has the normal ErrorResponse shape, `Retry-After` seconds
and no-store caching. It occurs before the controller/financial acceptance and consumes no
payment key. The frontend does not automatically retry financial POSTs; original intent keys
and existing recovery warnings remain required. Auth UI already presents a safe 429 message.

Keys never contain email/password/token/key/path input. The peer is the socket address;
`X-Forwarded-For` and Forwarded headers are not trusted. Behind a proxy/NAT the peer budget
is shared: tune the aggregate limit for that topology; do not enable arbitrary forwarded
identity to evade it. Budgets are per process, reset on restart and allow boundary bursts;
this is not distributed abuse protection or a global cluster quota. Early IP limiting runs
before bearer verification; sensitive actor limiting runs after real session authentication.
CSRF failures may terminate earlier in the security chain. Actuator keeps its existing
public-minimal/protected-detail authorization and is outside API budgets.

JSON requests are limited to 64 KiB, including chunked/unknown-length bodies, before DTO
parsing. Nesting is capped at 32, strings at 8,192 and number text at 128 characters; DTO
bounds, exact cents and ownership checks still apply. Unknown properties and duplicate keys
return 400. In particular client-supplied actor/reviewer/role fields are rejected, not ignored.
Query identity cannot override JWT identity. Concurrent duplicate normalized registration
returns the existing 409 contract rather than a generic persistence 503. Email-existence
privacy is deliberately unchanged; throttling is additional protection, not an enumeration cure.

Missing/invalid/revoked access credentials return a generic JSON 401 and `WWW-Authenticate:
Bearer`; authorization/CSRF failures return a safe JSON 403. No validation values, JWT decoder
exception or raw SQL is disclosed. Untrusted CORS preflight retains Spring's ordinary 403.
Existing exact credentialed CORS/HttpOnly cookies/CSRF remain; Retry-After is exposed alongside
Location and Idempotent-Replay. API headers add CSP `default-src 'none'; frame-ancestors 'none';
base-uri 'none'`, no-referrer and disabled camera/microphone/geolocation; Spring's nosniff,
frame, cache and HTTPS-only HSTS defaults remain. These JSON API headers are not a deployed
SPA-host policy. An actual static host must separately configure CSP/TLS/HSTS and SPA fallback.
For the existing MUI frontend, a starting same-origin host policy is `default-src 'self';
script-src 'self'; style-src 'self' 'unsafe-inline'; connect-src 'self'; img-src 'self' data:;
font-src 'self'; object-src 'none'; base-uri 'self'; frame-ancestors 'none'; form-action 'self'`.
The style exception supports Emotion; qualify this policy on the actual host before release.

## Offline database setup and migrations

Existing development Compose services, volumes, data and ports are unchanged. Local default
startup remains compatible with its owner connection/Flyway behavior. Deployment uses separate
credentials and **must** enable the `deployment` Spring profile; do not treat local mode as
least-privilege deployment. No existing database is automatically re-owned or reset.

For a **new disposable/deployment database**, the cluster operator supplies unique `DB_NAME`,
`DB_USERNAME` (runtime), `DB_MIGRATION_USERNAME` and distinct strong `DB_PASSWORD` /
`DB_MIGRATION_PASSWORD` in a protected environment, then runs:

```sh
# From backend/. Connect with the cluster operator account, never the runtime account.
# Set PGSSLMODE=verify-full and PGSSLROOTCERT for a remote psql connection.
psql -h HOST -U CLUSTER_OPERATOR -d postgres --file scripts/provision-database.sql
./mvnw -DskipTests package
java -jar target/securepay-0.0.1-SNAPSHOT.jar migrate
```

The bootstrap creates LOGIN roles with no superuser/CREATEDB/CREATEROLE/replication/BYPASSRLS,
a database owned by the migrator, no PUBLIC database access, and runtime CONNECT only.
CREATE deliberately fails on existing names; partial setup must be inspected by the operator.
Passwords are psql-quoted environment values, not literal Git values or command arguments;
never enable shell tracing/psql echo for provisioning. The migration command rejects remote plaintext or missing remote CA configuration, uses only the
migration credential, applies forward Flyway migrations and then the explicit runtime grant
script atomically. Migration success followed by grant failure exits unsuccessfully: fix the
privilege error and rerun the idempotent migrate command before starting runtime.

Run schema changes during a maintenance window. For an existing deployment, inventory
object/database owners and memberships, validate a restore/ownership-transfer plan on an
isolated copy, then apply it under operator control. Never run this bootstrap on development
volumes or use an unreviewed blanket REASSIGN OWNED/reset. The application cannot safely
infer ownership transfer for arbitrary existing installations.

Runtime gets schema USAGE, an explicit table SELECT list, required INSERT/UPDATE and function
EXECUTE. It cannot own/alter/drop schema objects, disable triggers, TRUNCATE, DELETE history,
write Flyway history/provisioning audit, alter user roles/passwords, enable a policy or change
cutover mode. Column UPDATE grants on users.updated_at, bank balance/version/timestamps,
ledger lock columns and fraud_policies.version support PostgreSQL FOR SHARE/UPDATE; immutable
triggers still deny actual ledger mutation. Neither mode nor policy approval columns are writable.
Reapplying grants first removes stale column-level grants as well as table grants.
Future tables/functions require review of `db/operations/runtime-grants.sql`; no permissive
future-table grants are installed. Default function PUBLIC execution is revoked for this owner.
Existing ledger, review, audit, sealing, fraud and one-way cutover constraints remain active.

## Controlled administrator provisioning

There is no public admin registration or promotion endpoint, default administrator, plaintext
password artifact or runtime-role promotion. The offline command creates a new administrator,
never overwrites an existing user/password/role. An existing email fails without partial effect.
Supply the existing registration fields plus a 12–500 character `reason` in a private UTF-8
JSON file/stdin; the password follows existing 12-character/72-UTF-8-byte policy and BCrypt 12.
Do not put the password in arguments, shell history, a committed file or the reason field.

```sh
# admin-input.json is generated privately (mode 0600) outside the repository; do not echo it.
java -jar target/securepay-0.0.1-SNAPSHOT.jar provision-admin < /private/path/admin-input.json
```

The process requires explicit migration credentials, starts no Spring HTTP/Kafka worker and
needs no JWT secret. V12 creates append-only `administrator_provisioning_audit` and a users
trigger. Runtime cannot create/promote ADMIN even via direct INSERT SQL. Trusted owner/operator
provisioning records user UUID, authenticated database principal, timestamp and reason atomically.
Direct privileged SQL promotions also record the truthful default `Direct privileged database
action`; no historical administrators are backfilled with invented provenance. Audit UUIDs are
snapshots without a user FK so later identity deletion cannot delete or rewrite evidence.
The management command validates the reason and fails closed with generic errors; it prints no
credentials/parser/SQL exception details. Existing assessment-correlated `audit_logs` are
unchanged. This operational audit is not added to the fraud-review REST API. Human operator
identity is an operating trust boundary; the database principal is authoritative. MFA/step-up
and a device/session-management UI remain future decisions, not supplied controls.

## Secrets and deployment startup

Backend supports exactly one direct value or explicit `_FILE` for `DB_PASSWORD`,
`DB_MIGRATION_PASSWORD`, `JWT_SECRET`, `KAFKA_SASL_JAAS_CONFIG`, Kafka truststore
password and `SERVER_SSL_KEY_STORE_PASSWORD`. Unset the direct value when using its file,
including example placeholders. Files must be regular non-symlinks, valid UTF-8, single-line,
nonblank and at most 16 KiB. Empty/example placeholder secrets fail at startup. One final newline is removed; significant spaces are preserved.
Mount files read-only, restrict owner/filesystem access and keep them outside Git. Environment
and filesystem access remain operator responsibilities; no Vault or automatic rotation is added.
Login/Register/AuthResponse toString is redacted, request-detail/SQL-bind logging is disabled,
and generic errors never print JDBC/parser/secret-file causes. Do not enable sensitive debug
logging or log DTO bodies. File errors identify only the setting name, not content/path.

Runtime deployment must use `SPRING_PROFILES_ACTIVE=deployment`, `DB_USERNAME` / runtime
`DB_PASSWORD[_FILE]`, `JWT_SECRET[_FILE]`, `DB_SSLMODE=verify-full`, explicit `DB_SSL_ROOT_CERT`
and HTTPS-only `AUTH_ALLOWED_ORIGINS` with Secure cookies. Remove migration password and
migration-password-file variables from runtime entirely. Flyway is disabled in this profile;
startup fails if re-enabled, runtime owns/inherits schema authority or has unsafe privileges.
Migration flags/credentials are rejected by the early environment hook before datasource or Flyway work.
The actual JDBC URL must contain one verify-full mode and the live connection must report TLS;
per-client effective Kafka maps are checked as well as environment settings, including hostname verification.
The default bind is loopback for a local TLS terminator; direct non-loopback serving requires
`server.ssl.enabled=true` with operator-supplied certificate/key store. Behind a local
terminator, set `SERVER_SSL_ENABLED=false`: the profile declares `server.ssl.*` properties, so
Spring Boot otherwise enables TLS and fails to start without a key store. TLS terminators must
restrict backend reachability and set browser HSTS themselves. No untrusted forwarded headers
are enabled. Deployment profile validation is tied to the active profile and cannot be disabled
by setting the informational hardened property false. Actual certificate chains/ingress are
operator-owned deployment qualification, not verified by local plaintext test containers.

## Authenticated Kafka preparation

The deployment profile supports SASL_SSL with SCRAM-SHA-256/512, explicit truststore/type/
password, hostname verification and external JAAS secret/file. If Kafka is enabled, missing
authenticated TLS settings prevent startup. Local Compose remains plaintext/loopback and
unchanged; no new broker or automatically enabled publisher/consumer/admission is introduced.
Use dedicated broker principals/ACLs: backend request/terminal writes and result/group reads;
scorer request/group reads and assessment/request-DLQ writes; topic administration and repair
are separate operator authority. The Python service already supports FRAUD_KAFKA SASL_SSL,
SCRAM credentials and explicit CA location; reuse that configuration, not a second transport.
Never pass Kafka or DB credentials into VITE variables. ACL enforcement/remote certificates,
secret rotation and real authenticated-broker tests remain deployment qualification; local
configuration tests do not establish TLS/ACL readiness or authorize asynchronous cutover.

## Targeted evidence and limitations

Observed focused evidence: **172 backend tests** across the selected security/auth, payment,
review, funding and PostgreSQL management/permissions runs, plus **6 real-HTTP integration
checks**, all passing with no failures/skips. The file-backed HTTP runner verifies actual
startup credential loading and financial reconciliation (87.66 / 12.34 EUR customer transfer
balances, four balanced journals/eight entries/six outbox events) with zero mismatches.
The packaged CLI also migrated a fresh database through all 12 versions and created one
audited administrator without Spring HTTP/Kafka startup; invalid input fails without exposing secrets.
Targeted Maven packaging, compiler checks, documentation formatting/local links and Python
runner syntax checks pass. No dependencies or Compose configuration changed.

From `backend/` (Docker/Java 21 required; use the existing private-cache setup if needed):

```sh
./mvnw -Dtest=ApiSecurityTest,SecretConfigurationTest,AuthServiceTest,ApiHardeningIntegrationTest,RateLimitIntegrationTest,AuthSessionIntegrationTest,AuthIntegrationTest,RuntimePermissionsIntegrationTest,ManagementCommandsIntegrationTest,PaymentApiIntegrationTest,FraudReviewApiIntegrationTest,SimulatedFundingIntegrationTest test
```

From the repository root:

```sh
python3 frontend/scripts/auth-integration.py
```

The HTTP runner now uses private mode-0600 DB/JWT secret files and its own temporary processes,
ports and PostgreSQL; it deletes only its owned resources. It does not use development data.
See PLAN.md for scope and remaining roadmap. New tests cover window concurrency/capacity,
peer spoofing, actor budgets, chunked body limits, strict JSON, safe errors/headers/CORS,
registration races, exact secret-file handling, deployment validation, real PostgreSQL grants,
CLI migration/provisioning/audit and unchanged financial/fraud controls. No full regression,
production ingress/TLS/ACL scan, load test or manual screen-reader audit is claimed.

Operational limitations include per-process rate budgets/restarts/NAT aggregation, manual
privilege/secret rollout and rotation, trusted operator/migrator authority, no automated existing
DB ownership conversion, and unqualified remote TLS/ACL/backup/HA behavior. Keep async off and
preserve all original payment/session recovery markers; security errors must never invent a
new payment key, approve a fraud hold or undo a final human decision.

References: [Spring Security filter architecture](https://docs.spring.io/spring-security/reference/servlet/architecture.html)
and [PostgreSQL 17 privileges](https://www.postgresql.org/docs/17/ddl-priv.html).
