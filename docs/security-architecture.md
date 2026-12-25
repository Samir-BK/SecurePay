# Security architecture and threat model — Phase 9.1

Assessment date: **2026-12-22 UTC**. Branch: `feature/security-devops`.
Initial source snapshot: `e68bfec`; integrated baseline: **`c059d27`**, containing the
complete Phase 8 head `8550c30`. This is a static architecture/source review, not a
penetration test, dependency-advisory audit, deployment assessment or fresh regression run.
Baseline integration imported existing commits without new runtime functionality;
9.1 documentation adds no runtime/configuration/dependency/model changes.
SecurePay is an educational simulated-EUR platform; this is not financial-service certification.

## 1. Baseline, evidence and interpretation

**Integration gate B0 — resolved:** the initial `e68bfec` checkout contained V1–V8
and lacked the Phase 8 implementation. Fetch/history inspection established that local
`main` and `origin/main` agree at **`c059d27`**, PR #5's merge of `e68bfec` and **`8550c30`**
(`feature/fraud-review-audit`). Their complete trees match the Phase 8 branch. The security
branch had no unique commits and was simply 34 commits behind main; the implementation
was not lost or missing from origin.

The branch was fast-forwarded to that verified baseline, preserving original history.
Saved Phase 9 documents were restored; PLAN.md conflicts were reconciled using Phase 8's
completed plan plus the Phase 9 architecture/acceptance roadmap. V9–V10, the services,
API/UI, tests and completion evidence are now present. No reset, force-push, branch deletion,
new feature or deployment occurred. Do not recreate V9/V10; retain this baseline in later work.

The [Phase 8 completion report](phase-8-completion.md) records **1,522 passing tests and
26 zero-discrepancy reconciliation checks**, including real-model review, SIGKILL/fenced
recovery and browser journeys. These are **prior baseline evidence**, not freshly rerun
regressions or security certification. Integration verification compares source/migration
content to the verified main/Phase 8 snapshots; it does not apply migrations to development
data or prove deployed privileges/TLS. Later acceptance tests remain planned requirements.

Evidence classes used throughout:

- **P — existing protection:** established in inspected current source/configuration;
  runtime/deployment efficacy is limited to previously recorded evidence.
- **V — confirmed source-level vulnerability:** an identifiable control failure with a
  supported consequence; explicitly distinguish source reasoning from a fresh reproduction.
- **G — confirmed control gap:** missing capability/configuration, without claiming that
  compromise, denial of service or data disclosure has been demonstrated.
- **U — unverified risk:** plausible condition needing targeted validation; not a finding
  of exploitability. **D — deployment-dependent:** outcome depends on exposure, network,
  effective permissions or infrastructure not observed here.
- The initial assessment marked Phase 8 protections reference-only. With B0 closed and
  source verified at `c059d27`, they are now **P**; their runtime test results remain prior
  evidence, not a new verification run.

Priorities are ordinal decisions, not CVSS scores: **P0** blocks dependent runtime work or
external/live activation; **P1** is required hardening before wider use; **P2** completes
operating assurance. An owner must record disposition, evidence and any time-limited
exception. Lack of a reproduced exploit is not permission to disregard a confirmed gap.

### Inspected evidence

| Area                   | Evidence and observations                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                                     |
| ---------------------- | --------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| Backend identity       | [SecurityConfig](../backend/src/main/java/com/securepay/config/SecurityConfig.java), [JwtConfig](../backend/src/main/java/com/securepay/config/JwtConfig.java), [JWT converter](../backend/src/main/java/com/securepay/security/SecurePayJwtAuthenticationConverter.java), [AuthService](../backend/src/main/java/com/securepay/service/AuthService.java), [PasswordConfig](../backend/src/main/java/com/securepay/config/PasswordConfig.java): allowlisted token algorithm/issuer/audience/required claims, current ACTIVE user/role checks, BCrypt cost 12 and generic invalid credentials. |
| API/financial boundary | [PaymentQueryService](../backend/src/main/java/com/securepay/service/PaymentQueryService.java), [LedgerPostingService](../backend/src/main/java/com/securepay/service/LedgerPostingService.java), [exception handling](../backend/src/main/java/com/securepay/exception/GlobalExceptionHandler.java), V1–V8 and [event architecture](event-driven-architecture.md): owned queries, bounded pages, ledger constraints, durable intent/outbox/inbox and fraud gates.                                                                                                                            |
| Browser                | [AuthProvider](../frontend/src/context/AuthProvider.tsx), [session transport](../frontend/src/api/session.ts), [Axios client](../frontend/src/api/client.ts), [RequireAuth](../frontend/src/routes/RequireAuth.tsx): memory-only bearer state, expiry, generation fences, credential binding before async work and cache cleanup. Logout clears client state only.                                                                                                                                                                                                                            |
| Scorer                 | [model loader](../ai-service/securepay_fraud/model_loader.py), [health lifecycle](../ai-service/securepay_fraud/main.py), [Kafka config](../ai-service/app/kafka/config.py), [risk storage](../ai-service/app/storage/store.py): trusted hashed-byte loading, strict contracts, durable original results, bounded retries and explicit offset commit.                                                                                                                                                                                                                                         |
| Infrastructure         | [Compose](../compose.yaml), [backend properties](../backend/src/main/resources/application.properties), [risk roles](../ai-service/docker/initialize-risk.sql), [risk DB config](../ai-service/app/storage/config.py), [fraud Dockerfile](../ai-service/Dockerfile): local plaintext transport, risk role separation, non-root/read-only fraud container and external secret files. CI/deployment scaffolding is not an implemented control.                                                                                                                                                  |
| Integrated Phase 8     | [Completion](phase-8-completion.md), [V9](../backend/src/main/resources/db/migration/V9__fraud_reviews_and_audit_logs.sql), [V10](../backend/src/main/resources/db/migration/V10__review_decision_execution.sql), [FraudReviewService](../backend/src/main/java/com/securepay/service/FraudReviewService.java) and [FraudReviewExecutionService](../backend/src/main/java/com/securepay/service/FraudReviewExecutionService.java): canonical reviews/audits, immutable decisions, audit-linked human authority and bounded recovery; matching verified baseline `c059d27` / `8550c30`.        |

## 2. Assets, actors and trust boundaries

| Asset                                                                                               | Protection goal                                                                                                                               |
| --------------------------------------------------------------------------------------------------- | --------------------------------------------------------------------------------------------------------------------------------------------- |
| Password hashes, signing/DB/Kafka secrets, bearer tokens and future session credentials             | Confidentiality, scoped access, revocation/rotation and no logs/build/browser-secret exposure. Login's intended token response is not a leak. |
| Accounts, exact balances, payments, journals/entries, fingerprints and original idempotency intents | Integrity, ownership, consistent atomic posting and reconciliation; no replay-induced duplicate funds movement.                               |
| Policy catalog, immutable acceptance snapshots, original assessment/result bytes and risk storage   | Provenance, correlation, availability and first-decision preservation; never substitute zero balances or invent approval.                     |
| Reviews, justifications, audit and execution intents (P)                                            | Restricted investigation access, irreversible decisions, canonical identity, fencing and tamper evidence.                                     |
| Personal data, account identifiers, event metadata and operational logs                             | Minimum disclosure, protected retention/access and sanitized errors. UUIDs/correlation identifiers are not authorization.                     |
| Trusted model/metadata, source, notebooks, dependency/image/build artifacts and MLflow records      | Approved provenance and controlled promotion; runtime must not trust an editable registry alias or untrusted serialized artifact.             |
| Kafka offsets/partitions, outboxes/inbox, leases, DB locks/connections and storage capacity         | Bounded work, availability, controlled recovery and no skipped/untracked failure.                                                             |

Actors include anonymous Internet clients, malicious authenticated customers, compromised
customer/admin browsers, authorized-but-abusive administrators, compromised internal
workloads, dependency/build contributors and privileged operators. Do not equate ADMIN
with unrestricted database ownership. A database/schema owner, host administrator or
compromised scorer is a stronger trust compromise than an ordinary API caller.

```mermaid
flowchart LR
    Browser[Untrusted browser / customer / admin] -->|TB1 HTTP, production TLS required| Edge[Web origin / proxy]
    Edge -->|TB2 validated bearer + untrusted input| API[Spring API / authorization / ledger]
    API -->|TB3 scoped database identity| Finance[(Financial PostgreSQL)]
    API -->|TB4 outbox publisher / result consumer, opt-in| Kafka[Kafka request / result / terminal topics]
    Kafka -->|TB4 strict request + explicit offsets| Risk[Python trusted scorer]
    Risk -->|TB5 separate risk identity| RiskDB[(Risk PostgreSQL)]
    Risk -->|TB4 durable original result| Kafka
    Operator[Operator / migration control plane] -->|TB6 schema and secret authority| Finance
    Operator -->|TB6 roles / credentials| RiskDB
    Build[Source / dependencies / offline MLflow] -->|TB7 reviewed immutable artifact promotion| Model[Read-only trusted model + metadata]
    Model --> Risk
```

TB1/2: frontend guards, decoded JWT payloads and TypeScript validation are not server
security boundaries. Money/owner/status supplied by a caller is untrusted. Current bearer
requests do not use ambient auth cookies; cookie-backed renewal would change this boundary.

TB3/5: financial and risk credentials/data must remain separate. The local risk network is
internal and risk PostgreSQL has no published host port. However the fraud service also
joins Compose's default network, shared with financial PostgreSQL/Kafka: network isolation
from the financial DB is not proven simply because credentials differ. Effective financial
DB privileges and host firewall rules have not been queried. No development DB was accessed.

TB4: a Docker/private network is not authenticated workload identity. Producer idempotence,
acks and `read_committed` do not identify the business sender. Strict event/model correlation
and immutable bindings limit misuse, but cannot prove an authorized scorer actually ran the
model if that scorer or its permitted producer identity is compromised.

TB6/7: DML immutability does not protect against a schema owner disabling triggers.
SHA-256 verification checks the configured trusted bytes; it does not establish provenance
if an attacker controls both the artifact and expected digest. Joblib loading is a trusted
code boundary, not safe arbitrary-file parsing. Keep MLflow offline and runtime upload,
training/model-management/public prediction endpoints absent.

## 3. Existing protections and confirmed/unverified findings

### Existing protections to retain

- **P:** JWT validation through established libraries and a fixed allowed algorithm,
  exactly 32 decoded signing-key bytes, issuer/audience/required claims, UUID identity,
  existing timestamp/skew behavior and current database user/role eligibility. Public
  registration creates CUSTOMER; ADMIN authorization and owned reads are server-side.
- **P:** BCrypt cost 12, 12-character minimum registration password, 72 UTF-8 byte upper
  bound and a dummy-hash comparison for unknown accounts. This is not a timing-resistance
  certification. Login intentionally returns a bearer token; 9.2 adds CSRF/refresh/logout and live DB session authority.
- **P:** Explicit DTOs/manual mappers, generic persistence errors, payment/transaction
  pages capped at 100, ownership-equivalent missing/non-owned errors, no raw entity exposure.
  Parameterized repository access is inspected evidence, not proof every injection path is safe.
- **P:** Exact EUR BigDecimal/lossless JSON/bigint cents; nonnegative balances, no overdraft,
  bounded values and fresh funds/eligibility checks. Immutable matched balanced journals,
  terminal payment guards, deterministic locks, versions and scoped key/fingerprint idempotency.
- **P:** Opt-in async admission off by default, one-way DB cutover, v2 server-side balance
  snapshots, strict threshold/domain gates, preserved first decisions, outbox/inbox deduplication,
  bounded deferred recovery and no synchronous fallback for gated work. Funding remains synchronous.
- **P:** Memory-only JWT, request/session revision fencing, role guards and private cache
  cleanup. Uncertain intents remain original-actor scoped; boolean reload markers fail closed
  instead of inventing a replacement payment. Memory storage does not make an XSS-safe browser.
- **P:** Protected Actuator details/metrics and public status-only health, bounded telemetry,
  sanitized Python diagnostics, non-root/read-only fraud image, mandatory model digest and
  hashed-byte snapshot before deserialization. Metadata's independent digest is optional in
  standalone settings; the Compose profile supplies an explicit metadata-pin configuration.
- **P:** V9 canonical pending review/audit creation and safe backfill; V10 immutable final
  decisions plus audit-linked execution authority. Approval is separate from completion;
  REVIEW_REQUIRED never becomes fake LOW_RISK. Rejection has no journal; approved posting
  rechecks all financial/policy/current-admin gates. Claims, leases, retry budgets and final
  audit are fenced; customer DTOs exclude private ML/admin evidence. These verified source protections must remain intact after B0 closure.

### Findings register

| ID      | Classification / evidence                                                                                                                                                                                                            | Impact and limits                                                                                                                                                                                                                                        | Priority / owner milestone                                                    |
| ------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------ | -------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- | ----------------------------------------------------------------------------- |
| B0      | G, resolved: initial `e68bfec` lacked Phase 8; the branch now includes `c059d27`, matching Phase 8 `8550c30`.                                                                                                                        | The branch had remained at Phase 7 while main merged PR #5. All original commits are preserved; saved Phase 9 documentation is reconciled. This was an integration mismatch, not a demonstrated exploit.                                                 | Closed by authorized fast-forward; retain baseline before 9.2.                |
| VULN-01 | Remediated in 9.2: previous JWT-only logout had no server session authority. V11 plus required JWT sid now enforce DB expiry/revocation.                                                                                             | Focused rotation/reuse/logout, concurrent requests, current-role and browser restoration tests cover the new control. Legacy JWTs require re-login. Production qualification remains separate.                                                           | P1 / 9.2 completed; ASVS v5.0.0-7.4.1.                                        |
| G1      | Addressed for one process in 9.3: bounded auth/peer/actor rate limits and request/parser bounds with 429/Retry-After.                                                                                                                | No distributed quota/load/DoS qualification; restart/window/NAT limits are documented.                                                                                                                                                                   | 9.3 local control complete; deployment/capacity evidence remains later scope. |
| G2      | Addressed for explicitly provisioned deployments in 9.3: offline migrator, restricted runtime allowlist and profile startup checks.                                                                                                  | Existing development/legacy owners are unchanged; actual grants/memberships/TLS and maintenance rollout must be verified before deployment.                                                                                                              | P0 before external deployment; 9.4 qualification remains.                     |
| D1      | D, configuration confirmed: local Kafka listeners are PLAINTEXT with no principal ACL setup in Compose; risk DB TLS is explicitly disabled on its local internal network.                                                            | Host Kafka/financial PG ports bind loopback, not all host interfaces. Local peers/default-network workloads are still a trust boundary. Remote confidentiality/sender identity is not qualified; no public exposure or spoofed posting was demonstrated. | P0 before remote/async deployment / 9.4–9.5.                                  |
| G3      | G/D: repository has no production ingress/frontend deployment security-header policy; exact credentialed auth CORS is implemented in 9.2; production CSP/HTML headers remain unqualified.                                            | Spring Security defaults still apply to API responses; absence of custom code does not prove all headers are missing or CORS is permissive. Production HTML/TLS/proxy behavior remains unverified.                                                       | P1 / 9.3, 9.5.                                                                |
| U1      | 9.3 redacts LoginRequest/RegisterRequest/AuthResponse string representations and disables sensitive request/SQL-bind logging.                                                                                                        | No observed credential leak was asserted. Operator/framework logs and audit free-text retention still need qualification.                                                                                                                                | 9.6 operating evidence remains.                                               |
| U2      | 9.3 maps the normalized-email unique-insert race to the existing safe 409 contract and adds a concurrent HTTP regression test.                                                                                                       | Uniqueness remains in PostgreSQL; email-existence privacy policy is unchanged.                                                                                                                                                                           | Focused fix verified; broader abuse/privacy policy remains operating scope.   |
| U3      | U/D: local 9.5 advisory/container scans and patch remediation are recorded; CI scanner gates are implemented. Hosted CodeQL, deployed TLS/privilege/backup audits remain unverified.                                                 | 9.5 identifies package advisories, including unresolved fraud-image release blockers; no application exploit is asserted. Pinned dependencies and safe parsers are controls, not vulnerability clearance.                                                | P1 / 9.5; assurance in 9.7.                                                   |
| G4      | G: original financial intent payload recovery remains process-local; authentication sessions are now durable; only boolean intent markers survive reload; offset history can shift and account creation has no idempotency contract. | Availability/support debt; not evidence of duplicate financial posting. Preserve replacement blocking and original-key semantics while deciding future UX/contracts.                                                                                     | P2 / 9.3, 9.6; no new financial feature authorized.                           |
| D2      | D: single local broker/volumes and privileged operator/model-promotion trust; no production HA/restore qualification.                                                                                                                | Authorized admin abuse, scorer compromise, model error/drift and schema-owner tampering remain residual risks. Synthetic-model scores are not real-banking assurances.                                                                                   | P0 before deployment acceptance; 9.4–9.7.                                     |

9.1 attempted no runtime exploit. VULN-01 was a source-confirmed gap, now addressed in 9.2; other absent
controls are labeled G rather than presented as demonstrated takeovers. This distinction
must survive issue tracking and future status reports.

## 4. STRIDE threats and treatment

S = spoofing, T = tampering, R = repudiation, I = information disclosure,
D = denial of service, E = elevation of privilege. Threats are scenarios, not findings
that every described outcome is currently exploitable.

| Threat                                                                                 | Boundary / STRIDE | Existing mitigation                                                                                                                             | Residual risk and required treatment                                                                                                                                  |
| -------------------------------------------------------------------------------------- | ----------------- | ----------------------------------------------------------------------------------------------------------------------------------------------- | --------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| T01: stolen credential/session impersonates a customer/admin                           | TB1–2 / S,E       | P: password hashing, validated JWT/current-user checks, memory-only tokens.                                                                     | 9.2 implements session termination; G1 remains: bound abuse and secure admin provisioning/step-up (9.2–9.3).                                                          |
| T02: user selects another owner, role, account or review                               | TB2 / S,E,I       | P: JWT actor, CUSTOMER defaults, owned repository queries and method/route roles. P: review current-admin locks and private investigation DTOs. | Preserve integrated object/function/property checks on new routes and replay (9.2–9.3).                                                                               |
| T03: changed payload/key or concurrent recovery causes extra posting                   | TB2–4 / T,E       | P: canonical fingerprint, actor/type/key scope, locks, unique journal, outbox/inbox. P: immutable decision tuple and fenced review intent.      | Auth refresh/rate errors must never create a new financial intent or weaken transactions (all milestones).                                                            |
| T04: internal producer impersonates scorer or replays/conflicts with first verdict     | TB4 / S,T,E       | P: strict v2 inputs, catalog/deadline/model/threshold correlation, immutable bindings and deduplication.                                        | D1: authenticated topic/group-scoped identities; untrusted producer must not publish results. Authorized scorer compromise remains a residual trust risk (9.4).       |
| T05: offline artifact/config is replaced or wrong model is promoted                    | TB7 / T,E         | P: explicit trusted model pin, read-only mounts, size bounds, exact hashed bytes, metadata/feature/class checks.                                | Require approved artifact+metadata provenance and separate promotion authority; no runtime registry-alias auto-loading. No unsafe-file exploit is asserted (9.4–9.5). |
| T06: administrator denies a decision or edits evidence                                 | TB2–3,6 / R,T,E   | P: immutable redrive audit. P: canonical reviewer/justification/result links and final review/audit DML guards.                                 | Privileged DDL can disable guards; separate roles, protected audit retention and high-risk admin authentication are required (9.2, 9.4, 9.6).                         |
| T07: browser rendering/redirect or stale async response leaks private state            | TB1–2 / I,S,E     | P: React text rendering, validated targets, session revision fences and cache clearing. P: actor-isolated review retry state.                   | No XSS/open redirect demonstrated. Verify production CSP/headers/origins and real session switching; do not persist bearer/retry secrets in Web Storage (9.3).        |
| T08: tokens, model evidence, justifications or connection details enter responses/logs | TB1–6 / I,R       | P: DTOs, sanitized persistence errors, restricted management endpoints and Python errors. P: exact safe customer field allowlists.              | U1: validate logs including framework paths and proxy errors; avoid raw bodies/secrets, restrict access/retention and standardize safe 401/403 (9.3, 9.6).            |
| T09: repeated API calls, messages or stale retries exhaust resources                   | TB1–5 / D         | P: page/event/model size limits, bounded batches/backoff/leases, risk DB timeouts, one-record offset discipline.                                | G1/D2: route/actor/global budgets, connection/body/query limits, broker quotas and backlog alerts; load impact unverified (9.3, 9.4–9.6).                             |
| T10: compromised app/CI workload reaches DB, secrets, host or unintended egress        | TB3–7 / E,T,I     | P: separate risk credentials, internal risk network, non-root/read-only fraud process and no model upload API.                                  | Financial runtime role/network isolation and CI secret exposure need qualification. Do not grant Docker socket/schema-owner access to ordinary runtime (9.4, 9.5).    |
| T11: config rollback, outage or restore bypasses pending fraud/review holds            | TB3–6 / T,E,D     | P: one-way cutover, no synchronous gated fallback, durable first results/outbox/inbox. P: canonical review intent/holds/budget fences.          | Prove paired restore/replay/reconciliation; disabling a node flag cannot authorize pending work or clear dedup state (9.6–9.7).                                       |
| T12: SSRF/untrusted downstream data or stale API inventory enables a new path          | TB2,4,7 / I,E,D   | P: no public fetch-URL/model-upload endpoint, configured service targets and strict response/event schemas.                                     | No SSRF is established. Maintain endpoint/egress inventory; any future URL-fetch capability requires a new boundary review (9.3–9.5).                                 |

## 5. Architectural decisions and prioritized requirements

**SEC-01 / P0 — source baseline, B0 closed:** the authorized fast-forward integrated
all Phase 8 source/tests/docs at `c059d27`. Preserve V1–V10 and the proven baseline lineage;
subsequent schema changes must be forward-only after integrated V10. Retain the recorded
migration/source comparison. New implementation tasks must rerun affected integration
checks as appropriate; no regression run is claimed for this integration.

**SEC-02 / P1 — session authority (implemented in 9.2):** V11 session/digest persistence,
short-lived JWT `sid`, row-locked rotation, reuse detection, expiry and server revocation are
implemented. Access JWTs remain memory-only. See [session contracts](authentication-sessions.md)
for lifetimes, simultaneous renewal, rollback, migration compatibility and remaining limits.
Device/session UI, administrator provisioning/step-up, rate limiting and key-rotation operations
remain later scopes; no enterprise identity infrastructure is implied.

**SEC-03 / P1 — cookie CSRF boundary (implemented in 9.2):** login, refresh and logout
require CSRF cookie/header validation and explicit Origin checks. Host-only HttpOnly/Secure/
SameSite=Strict cookies authorize renewal/logout only. Exact credentialed CORS is configured;
financial endpoints still require a bearer JWT plus DB authority. Browser decoding supplies
consistency/expiry hints, never authorization. Production CSP/TLS/proxy qualification remains
9.3/9.5 work; loopback HTTP requires the explicit restricted Secure-cookie override.

**SEC-04 / P1 — least authority and controlled administration:** public registration cannot
grant ADMIN. Provision initial administrators through an audited restricted management
workflow, not shipped passwords/open APIs. Decide MFA/step-up and separation of duties for
funding, review and repair; public privileged access must not rely on an undocumented
exception. Require current eligibility even on identical retries. Separate financial and
risk runtime/migrator/operator credentials and restrict DDL, network access and secret reads.

**SEC-05 / P1 — bounded abuse:** document configurable per-route/per-actor/global budgets,
including public authentication, registration, account creation and financial/review reads
and commands. Rate-limit keys and telemetry labels must not have attacker-controlled
unbounded cardinality. Trust forwarded client identity only through explicitly trusted
proxies. Rejected requests must not partially post, consume a new intent key or induce an
automatic POST retry. Before acceptance, identity/limiter-store failure must not grant
unbounded or unauthenticated financial authority; define and test the conservative failure
policy. Preserve Location/original-payload recovery for uncertain outcomes.

**SEC-06 / P0 before external/async deployment — workload trust:** TLS with certificate
verification and authenticated per-service Kafka identities/ACLs are required outside the
explicit local test/development profile. Backend relay writes only request/terminal and
necessary diagnostics; backend consumer reads results/its group; scorer reads requests/its
group and writes only assessments/required request DLQ. Scorer must not write requests,
terminal facts or the financial DB. Topic/ACL administration and repair are separate
operator authorities. Retain ack-after-durable-effect, stable identities and original bytes.

**SEC-07 / P1 — trusted artifacts, secrets and delivery:** credentials never enter VITE_*,
images, fixtures promoted to runtime or build logs. Keep model/metadata pins and read-only
loading; require both independent pins in a deployment manifest. Runtime MLflow/model
upload stays absent. Review immutable artifacts/SBOM/provenance before promotion; a
`candidate` alias is not deployment approval. Extend existing containers, never add a
second assessor or retry engine to solve security requirements.

**SEC-08 / P2 — accountable operations:** protected security events, constrained diagnostic
responses, retention/access policies and tested reconciliation/restore must complement the
existing financial audit. Do not call ordinary telemetry a complete security audit. Recovery
must preserve identities, deduplication, holds and monotonic budgets across both databases
and Kafka offsets. Sensitive details never go to customer APIs or unauthenticated health.

### Financial/fraud requirements that no milestone may weaken

- EUR exact cents and bounds; no overdrafts, arbitrary balance edits or rounding. Each
  completed payment has one sealed balanced journal/two immutable entries; pending/rejected
  payments have none. Simulated funding remains current-ADMIN-only and fraud-exempt.
- Preserve independent durable acceptance versus atomic posting/rejection, scoped financial
  idempotency/fingerprints, deterministic payment → sorted user → sorted account locks,
  versions and bounded deadlock/serialization retries. Session renewal is not financial replay.
- Fraud snapshots are server-derived pre-execution balances, not client authority. Missing
  v1 balances never become zero; unsupported input cannot get automatic LOW_RISK. Equality
  to threshold requires review; fresh funds/eligibility/policy/deadline checks remain mandatory.
- Preserve first result and exact-byte deduplication, inbox/outbox, no skipped offsets and
  no synchronous fallback for gated pending work. Python never writes financial state.
- Preserve integrated V9/V10 review/audit/intent protections after B0 closure: no fake LOW_RISK,
  metadata-only approvals, mutable final decisions, reset budgets or stale-lease posting.
  Approval and execution DONE are not financial completion. No review/fraud/admin evidence
  is exposed to customers. Exact original recovery and session/owner isolation remain intact.
- Keep `TRANSFER_ASYNC_ENABLED=false` and all existing opt-in defaults unchanged in 9.1.
  Security hardening/rollback must never reverse the DB gate or silently release holds.

## 6. Finalized Phase 9 milestones and acceptance criteria

The roadmap is consolidated to seven milestones by the 9.2 implementation request.
Owners remain maintainer/backend/frontend for 9.2/9.3, data/event/platform for 9.4/9.5,
and operations/security for 9.6/9.7. The SEC/threat requirements above remain authoritative.

| Milestone | Scope                                                       | Status / acceptance criteria                                                                                                                                                                                          |
| --------- | ----------------------------------------------------------- | --------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------- |
| 9.1       | Security architecture and threat modelling                  | Design complete; classify threats, evidence, trust boundaries and remaining risk against applicable ASVS/API guidance.                                                                                                |
| 9.2       | Authentication and session management                       | Implemented; V11 durable sessions/digests, short JWTs, rotation/reuse/revocation, CSRF/cookies, frontend restoration and isolated focused evidence.                                                                   |
| 9.3       | API security, rate limits, database permissions and secrets | Implemented within the controlled/local scope; [9.3 guide](api-security-and-deployment.md) records bounded budgets, strict requests/errors/headers, management CLI, V12 audit, runtime grants and startup validation. |
| 9.4       | Docker hardening and GitHub Actions CI/CD                   | Implemented within recorded local/image/workflow scope; production TLS/ACL/deployment is not qualified.                                                                                                               |
| 9.5       | Security scanners and finding triage                        | Implemented source/image/CodeQL gates, SBOMs and Dependabot; 53 unfixed HIGH fraud findings have exact temporary 9.6 exceptions; monitoring fixable HIGH and hosted qualification remain open.                        |
| 9.6       | Monitoring, observability and security-gate adjustment      | Implemented protected scrape/UI, bounded metrics, redacted correlation and reviewed temporary fraud exceptions. Fixable monitoring findings still block. Operating/paired-restore qualification remains later work.   |
| 9.7       | Integrated security validation and Phase 9 completion       | Planned; applicable ASVS evidence, complete backend/frontend/HTTP/browser/Python/ML regression and reconciliation, recorded manual gaps and time-limited exceptions. Phase 10 deployment requires separate approval.  |

Standards mappings: 9.2 covers applicable ASVS V6/V7/V8 and API2; 9.3 covers V2/V3/V6/V8/
V16 and API1–6/9; 9.4 covers V12/V13 and API8/10; 9.5 covers V12/V13/V15/V16 and API7–10;
9.6 covers V13/V16 and API4/8/10; 9.7 verifies all applicable requirements. These are scope
references, not claims of complete ASVS compliance. Existing threat/SEC IDs remain stable.

9.2 evidence is linked in [PLAN.md](../PLAN.md#92-focused-implementation-evidence).
Only affected checks run during 9.2. Full integrated regression/reconciliation remains the
9.7 exit gate. Administrator bootstrap/step-up and production browser policies remain 9.3;
no live deployment/cutover is authorized. Dependencies: B0 closed → 9.2 → 9.3;
9.4 informs 9.5, then 9.6 operating evidence and 9.7 final review.

## 7. Standards, evidence and release decisions

Use **OWASP ASVS 5.0.0**, selecting applicable Level 2 requirements as the target baseline,
and **OWASP API Security Top 10 — 2023** as an abuse-coverage lens. This is neither a claim
of current L2 compliance nor a substitute for a versioned requirement-by-requirement matrix.
Exact IDs must carry the `v5.0.0-` prefix; chapter references in the roadmap are scoping
references, not fabricated claims of individual requirement satisfaction.

API coverage: API1/3/5 govern object/property/function authority, API2 identity, API4/6
resource/business-flow abuse, API7 outbound-fetch boundaries, API8 deployment, API9
inventory and API10 internal/downstream trust. API7 is considered even though no public
URL-fetch interface was found; do not invent an SSRF finding to fill the list.

Future evidence rows must include `requirement ID / threat ID / owner / applicability /
status / source revision / configuration / test artifact / remaining risk / exception expiry`.
Statuses are planned, verified, failed, unverified or justified-not-applicable. Existing
positive tests do not alone establish adversarial coverage. Never downgrade a failing
financial assertion, suppress a warning, reset counters or use a new key just to pass.

9.1 performed only source/reference inspection, primary-reference verification and static
documentation checks. Runtime behavior, dependency advisories, effective deployed headers,
privileges, TLS/ACLs, logs and backup restores need the later named verification. No
regression, exploit, load test, scanner or live service/DB access was performed in 9.1.
9.2 adds focused disposable runtime checks as recorded in PLAN.md, not a full regression run.

### References

- [OWASP ASVS project and stable 5.0.0 downloads](https://asvs.owasp.org/downloads/).
- [ASVS 5.0.0 source](https://github.com/OWASP/ASVS/tree/v5.0.0/5.0/en), including
  [V6 Authentication](https://raw.githubusercontent.com/OWASP/ASVS/v5.0.0/5.0/en/0x15-V6-Authentication.md),
  [V7 Session Management](https://raw.githubusercontent.com/OWASP/ASVS/v5.0.0/5.0/en/0x16-V7-Session-Management.md),
  [V8 Authorization](https://raw.githubusercontent.com/OWASP/ASVS/v5.0.0/5.0/en/0x17-V8-Authorization.md),
  [V3 Web Frontend Security](https://raw.githubusercontent.com/OWASP/ASVS/v5.0.0/5.0/en/0x12-V3-Web-Frontend-Security.md),
  [V12 Secure Communication](https://raw.githubusercontent.com/OWASP/ASVS/v5.0.0/5.0/en/0x21-V12-Secure-Communication.md),
  [V13 Configuration](https://raw.githubusercontent.com/OWASP/ASVS/v5.0.0/5.0/en/0x22-V13-Configuration.md),
  [V15 Secure Coding and Architecture](https://raw.githubusercontent.com/OWASP/ASVS/v5.0.0/5.0/en/0x24-V15-Secure-Coding-and-Architecture.md),
  [V16 Security Logging and Error Handling](https://raw.githubusercontent.com/OWASP/ASVS/v5.0.0/5.0/en/0x25-V16-Security-Logging-and-Error-Handling.md).
- [OWASP API Security Top 10 — 2023](https://api-security.owasp.org/editions/2023/en/0x11-t10/).
- [OWASP Threat Modeling Cheat Sheet](https://cheatsheetseries.owasp.org/cheatsheets/Threat_Modeling_Cheat_Sheet.html).
- Local source and earlier evidence: [PLAN.md](../PLAN.md),
  [Phase 7 real-model integration](phase-7-integration-review.md),
  [backend financial review](../backend/docs/event-driven-financial-integrity-review.md),
  [risk recovery](risk-failure-recovery.md), [Python transport](python-kafka-integration.md),
  [fraud container operations](fraud-container-operations.md),
  [Phase 8 completion](phase-8-completion.md) and [Phase 8 integrity evidence](phase-8-integration-review.md).
  Their integrated commit provenance is recorded above.

## 9.2 implementation delta

The original 9.1 threat model is historical assessment evidence. Its access-only/no-refresh
and disabled-CSRF statements describe that baseline, not the current runtime. Session
restoration now uses only HttpOnly refresh cookies; browser access tokens remain memory-only.
Server-side logout/reuse/expiry checks supplement the existing current-user/role/owner checks.
No financial transaction, review gate, Kafka identity or model trust rule changes in 9.2.
Remaining gaps include abuse limits, administrator lifecycle, production headers/TLS/ACLs,
privilege separation, artifact/CI security and operating qualification; admission remains off.

## 9.3 implementation delta

[9.3 implementation and operating guide](api-security-and-deployment.md) implements bounded
local rate limits, strict input/error/header controls, controlled offline administrator creation,
V12 append-only operational audit, separate migration/runtime roles and grants, file secrets
and deployment-profile validation/TLS-Kafka preparation. G1 is addressed within a single
process; G2 is addressed for explicitly provisioned deployments, not automatically changed
legacy/development databases. U1 DTO string logging is redacted; U2 concurrent registration
now has stable 409 handling. Production host headers/TLS/ACL efficacy, scanning, secret
rotation, multi-node budgets and recovery qualification remain unverified/later work. No
cutover or live transport policy is approved. PLAN.md records targeted rather than full evidence.

## 9.4 implementation delta

[Container and CI operations](containers-and-ci.md) adds image hardening, an explicit isolated
local Compose stack, same-origin production asset serving and read-only validation/gated GHCR
publication. Pinning, privilege boundaries and startup evidence do not qualify a live TLS/ACL
or Rahti deployment. Main protection/workflow review/GHCR policy remain repository-owner
responsibilities. The local container exception is limited to loopback origins and never
replaces strict deployment transport checks. An ORM column-grant mismatch was confirmed and
fixed with DynamicUpdate; no account-status privileges or financial gates were relaxed.
The current requested roadmap is 9.4 Docker/CI, 9.5 scanners, 9.6 operating qualification and
9.7 final regression; earlier data/service-trust release requirements remain outstanding.

## 9.5 implementation delta

[Automated scans](security-scanning.md) add CodeQL security-extended, Trivy source/dependency/
configuration/image checks, resolved Python inventories, CycloneDX SBOMs and Dependabot.
HIGH/CRITICAL and secret findings block exact-archive publication, including unfixed findings.
No exceptions currently exist. Patch-level Java and same-release OS fixes clear backend and
frontend image blockers. The [fraud-image follow-up](fraud-container-security.md) reduces its
89 HIGH/CRITICAL findings to 53 HIGH and zero CRITICAL on AMD64/ARM64; the remaining findings
still block release and are not proof of an exploitable application path. Hosted CodeQL and repository
rules/permissions require GitHub verification. No deployment, full regression, model change or
asynchronous activation is authorized by this milestone. Original threat-model evidence above
retains its historical inspection date; current scanning results are linked separately.

## 9.6 monitoring and gate delta

[Internal metrics and redacted correlation logs](monitoring-and-observability.md) use separate
file-backed machine credentials, bounded labels and no financial/customer/model detail.
The [16-advisory review](security-exceptions.md) permits only exact unfixed HIGH fraud package
matches for 30 days; CRITICAL, fixable HIGH and all unreviewed findings still block. Monitoring
image scans are required and receive no exception. Operational/restore/HA and hosted GitHub
qualification remain open; no activation/deployment is authorized by dashboards or passing metrics.
