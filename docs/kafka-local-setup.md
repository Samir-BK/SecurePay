# Kafka foundation — Milestone 6.2

**Current Phase 6 checkpoint:** Phase 6 is complete within its disabled-admission scope. This guide retains the 6.2
infrastructure baseline; the full request/terminal relay, result consumer, audited recovery
and 6.7 evidence are summarized in the [completion report](phase-6-completion.md).
Keep asynchronous admission off; no real scorer or live cutover is supplied.

**Current checkpoint:** Milestone 6.3 adds a separately enabled [terminal outbox publisher](outbox-publisher.md).
The 6.2 scope below remains the infrastructure baseline. [Milestone 6.4](asynchronous-transfer-foundation.md)
adds disabled async request acceptance/persistence and DB fraud gates.
[Milestone 6.5](fraud-result-consumer.md) adds opt-in validated consumption/inbox/recovery;
a real scorer and live asynchronous cutover remain absent.

Milestone 6.2 supplies infrastructure/configuration only. Payment services, REST
contracts, Flyway V1/V2/V3, ledger guarantees, synchronous transfers and simulated
funding are unchanged. There were no publishers in 6.2. The current 6.3 publisher is separately opt-in; business
listeners, inboxes, fraud models and asynchronous cutover remain absent. See [the approved direction](event-driven-architecture.md).

## Versions and local topology

- Broker: pinned `apache/kafka:4.4.0`, JVM image, combined broker/controller in KRaft mode.
- Existing Spring Boot 4.2.0 manages Spring Kafka 4.2.0 and Kafka clients 4.4.0;
  dependencies have no independent version overrides. Testcontainers is managed at 2.0.5.
- One broker/controller, node ID 1, static quorum; persistent `kafka_data` named volume
  stores logs and KRaft metadata. The cluster ID is a stable public identifier, not a secret.
- Host clients use `localhost:9092` by default, bound only to 127.0.0.1. Container
  clients on the Compose network use `kafka:19092`. The controller at `kafka:9093`
  and internal listener are not published to the host. There is no backend container yet.
- Plaintext, RF=1 and min ISR=1 are local-only. There is no broker disk-loss tolerance,
  TLS, SASL or ACL deployment. Do not expose this broker to untrusted networks.

The selected image and managed clients are verified together by the isolated integration
tests; a running broker alone does not demonstrate event-driven financial processing.
References: [official Kafka image](https://kafka.apache.org/44/getting-started/docker/),
[Spring Boot Kafka support](https://docs.spring.io/spring-boot/reference/messaging/kafka.html),
[Testcontainers Kafka](https://java.testcontainers.org/modules/kafka/).

## Start locally

From the repository root, copy `.env.example` to `.env` only for first setup. Preserve
existing secrets and database volumes. PostgreSQL/backend setup remains in [README](../README.md).

```sh
docker compose config --quiet
docker compose up -d --wait kafka
docker compose ps kafka
docker compose exec kafka /opt/kafka/bin/kafka-topics.sh --bootstrap-server kafka:19092 --list
```

An empty topic list before Spring provisioning is expected. The health check runs a
broker metadata request every 10 seconds, with a 20-second start period, 10-second
request timeout and ten retries. Kafka has no dependency on PostgreSQL startup.
The existing PostgreSQL service, host port, credentials and volume are unchanged.

To provision topics, export your shell-compatible root `.env` as described in README,
set the opt-in flag and start/restart the backend:

```sh
set -a
. ./.env
set +a
export SECUREPAY_KAFKA_ENABLED=true
cd backend
./mvnw spring-boot:run
```

Compose reads `.env` automatically; Spring does not. After editing `.env`, re-export its
values before restarting Spring. Host-port overrides must be applied to Compose too:
set `KAFKA_HOST_PORT=19094` and `KAFKA_BOOTSTRAP_SERVERS=localhost:19094` together, then
recreate the Kafka service and restart the backend. Container clients still use `kafka:19092`.
The host advertised address is intentionally localhost; remote-host access is not supplied.

## Environment and settings

| Variable                           | Default          | Meaning                                                                         |
| ---------------------------------- | ---------------- | ------------------------------------------------------------------------------- |
| `SECUREPAY_KAFKA_ENABLED`          | `false`          | Registers topic definitions and enables Spring admin startup provisioning only  |
| `KAFKA_HOST_PORT`                  | `9092`           | Compose loopback host mapping and advertised host port                          |
| `KAFKA_BOOTSTRAP_SERVERS`          | `localhost:9092` | Spring bootstrap list; container clients instead use `kafka:19092`              |
| `KAFKA_SECURITY_PROTOCOL`          | `PLAINTEXT`      | Spring transport protocol; changing it alone does not configure broker security |
| `KAFKA_TOPIC_PARTITIONS`           | `3`              | Partition count on all six topics; do not change on active streams              |
| `KAFKA_TOPIC_REPLICATION_FACTOR`   | `1`              | Topic RF; must fit available brokers                                            |
| `KAFKA_TOPIC_MIN_IN_SYNC_REPLICAS` | `1`              | Minimum ISR; validated positive and no greater than RF                          |

Topic definitions use three partitions, `cleanup.policy=delete`, minimum ISR 1 and
unclean leader election disabled:

| Topic                            | Retention |
| -------------------------------- | --------- |
| `securepay.payment-requests.v1`  | 7 days    |
| `securepay.fraud-assessments.v1` | 7 days    |
| `securepay.payment-events.v1`    | 30 days   |
| Each business topic plus `.dlq`  | 14 days   |

Broker and consumer auto topic creation are disabled. `KafkaTopicConfig` explicitly
registers all six topics when enabled. Spring Admin creation is idempotent on restart;
existing topics are not deleted. Existing configuration/replica drift is not automatically
repaired: verify with `kafka-configs.sh`/`kafka-topics.sh` and plan reviewed operations.
Spring Admin can increase partitions if the configured count increases; this is why
changing the partition setting on an active stream is prohibited without a migration.
For a later three-broker secure deployment, RF=3/min ISR=2 is the proposal, not a setting
that works with this single-broker Compose service.

The producer uses string keys, exact byte-array values, `acks=all`, idempotence,
max in-flight=1, delivery timeout 20 seconds, request timeout 10 seconds and bounded
metadata blocking 10 seconds. Its 128 KiB request limit allows framing around the future
64 KiB application-value cap. No JSON/JPA serialization or type headers are used.
The 6.3 publisher now validates terminal schemas/size and sends persisted original bytes;
request/result validation and consumers remain future work.

The consumer uses string keys/raw bytes, group `securepay-fraud-results-v1`, no auto
commit or auto creation, earliest offset reset, read-committed isolation, one record per
poll and manual-immediate acknowledgement. Listener startup stays **disabled**, even
when infrastructure is enabled. No business listener exists. Later inbox processing must
commit PostgreSQL work before acknowledging offsets; these settings do not implement it.
No Kafka transaction manager or distributed exactly-once claim is introduced.

## Broker outages and storage

With the default opt-out, Spring Admin does not connect and no topics are registered.
With opt-in, admin attempts are bounded (5-second request / 10-second API and operation
limits) and failure is logged without failing application startup. Payments/funding do
not call Kafka. If provisioning failed, restore the broker and restart the backend to
retry; there is no background provisioning recovery worker. Backend health alone does
not certify Kafka connectivity. Use Compose health and explicit topic inspection.

`docker compose stop kafka` preserves storage. `docker compose up -d kafka` starts it
again; recreating the container also reuses its named volume. Do not use `down -v` on
your development project: it would delete PostgreSQL and Kafka data. When the 6.3 relay is enabled, its durable retries/leases recover terminal publication
without posting money. No financial consumer exists; see its operating guide.

## Tests

Java 21+ and Docker are required. No local Compose service or development data is used:

```sh
cd backend
./mvnw -Dtest=KafkaConfigurationTest,KafkaInfrastructureIntegrationTest test
./mvnw test
# Existing financial/configuration tests, without starting any Kafka container:
./mvnw '-Dtest=!KafkaInfrastructureIntegrationTest' test
```

The targeted suite checks opt-out startup with an unreachable broker, producer/consumer
settings, invalid topic settings, single-node connectivity, all six topic policies,
idempotent provisioning and key/raw-byte message exchange with explicit offset commits.
The Kafka test owns a disposable Testcontainers KRaft broker using the same pinned image;
existing PostgreSQL financial integration tests explicitly disable Kafka provisioning,
even if a developer exported the opt-in flag. Test fixtures never execute financial
messages or imply a production fraud approval.

Compose validation should use a separate project, unused host port and its own volume;
start only `kafka`. Check both host and container listeners and persistence across container
recreation, then remove only that disposable project's resources. Never restart existing
development services for infrastructure tests.

## Validation recorded on 2026-12-17

- Targeted command above: **8 tests passed** (5 configuration, 3 Kafka integration),
  zero failures/errors/skips.
- `./mvnw test`: **306 tests passed**, zero failures/errors/skips, including the existing
  financial HTTP smoke and PostgreSQL regression suites. The previous baseline was 298;
  the eight additions are infrastructure checks.
- `docker compose config --quiet` passed using the example environment.
- A separate disposable Compose project with an unused host port became healthy. A
  Java Kafka client produced/read exact key/value bytes through the host listener;
  another container queried metadata through `kafka:19092`. The original marker message
  remained readable after force-recreating the broker with its volume retained.
- Only that disposable project's broker/network/volume were removed afterward. Existing
  development PostgreSQL containers were left running. No development data was accessed.
- Managed dependency resolution confirmed Spring Kafka 4.2.0, Kafka clients 4.4.0 and
  Testcontainers 2.0.5. Documentation formatting, local links and Git whitespace checks passed.

Frontend/browser suites were not rerun: no frontend or HTTP/business contract changed.
This does not validate multi-broker failover, deployment security or application event processing.

## Scope and next work

Milestone 6.3 implements terminal publication/leases, strict terminal validation and durable
relay retries/quarantine. Request schemas, consumer deduplication, assessed transfer
execution and full operational observability remain later milestones.
The design requires a real approved assessor before async cutover. No fallback or fake
production approval is enabled by `SECUREPAY_KAFKA_ENABLED`.
