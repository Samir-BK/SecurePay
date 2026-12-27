# Deployment on CSC Rahti

The public demo runs at **<https://securepay.samirbk.dev>** (first deployed 26 December 2026)
on [CSC Rahti](https://docs.csc.fi/cloud/rahti/), an OpenShift/OKD service. It is an
educational simulation: no real money or banks, and visitors should use made-up details only.

## What runs

```mermaid
flowchart LR
    Browser -->|HTTPS| Router[Rahti router: TLS ends here]
    Router -->|HTTP :8080| Web
    subgraph Pod[securepay pod]
        Web[Nginx: React build] -->|127.0.0.1:8081| API[Spring Boot]
    end
    API -->|TLS verify-full| DB[(PostgreSQL: securepay)]
    API <-->|SASL over TLS| Kafka{{Kafka}}
    Kafka <-->|SASL over TLS| Fraud[Python fraud service]
    Fraud -->|TLS verify-full| Risk[(PostgreSQL: securepay_risk)]
```

The web app, API, PostgreSQL, Kafka and the fraud service run there, with an automatic
Let's Encrypt certificate. Monitoring is not deployed. Both databases are on one PostgreSQL
server with separate accounts.

Since 27 December 2026 the database is in **asynchronous** mode with the demo fraud policy
`demo-v1` (model 1.0.0, threshold 0.25): every customer transfer is assessed before it can be
posted. Administrator funding is not assessed. The same day the maintainer confirmed on the
live site that a normal transfer completed, and that a held transfer was approved and
completed. Rejection was not tried on the live site.

## Files

All are in [`infrastructure/rahti/`](../infrastructure/rahti/).

| File | Creates |
| --- | --- |
| `postgres.yaml` | Database Deployment, 2 GiB volume, Service with a serving certificate, CA ConfigMap |
| `db-setup-job.yaml` | One-off Job: the migration and runtime roles and the database |
| `migrate-job.yaml` | One-off Job: Flyway migrations and runtime grants |
| `admin-tool.yaml` | Temporary pod for creating an administrator |
| `kafka.yaml`, `kafka-start.sh`, `kafka-setup.sh` | Single-node Kafka with a 2 GiB volume; topics and permissions |
| `risk-setup.sql`, `risk-setup-job.yaml` | One-off Job: the fraud service's database and roles |
| `risk-migrate-job.yaml` | One-off Job: the fraud service's schema |
| `model-upload.yaml` | 1 GiB model volume and a temporary pod for filling it |
| `fraud.yaml` | Fraud service Deployment |
| `nginx.conf` | `frontend/docker/nginx.conf` adapted to proxy inside the pod |
| `app.yaml` | Application Deployment (web + backend) and Service |
| `https.yaml` | cert-manager Issuer and Certificate, and the public Ingress |
| `cutover.sql`, `cutover-job.yaml` | **One-way** switch to fraud-checked transfers |

## Files

All are in [`infrastructure/rahti/`](../infrastructure/rahti/).

| File | Creates |
| --- | --- |
| `postgres.yaml` | Database Deployment, 2 GiB volume, Service with a serving certificate, CA ConfigMap |
| `db-setup-job.yaml` | One-off Job: the migration and runtime roles and the database |
| `migrate-job.yaml` | One-off Job: Flyway migrations and runtime grants |
| `admin-tool.yaml` | Temporary pod for creating an administrator |
| `nginx.conf` | `frontend/docker/nginx.conf` adapted to proxy inside the pod |
| `app.yaml` | Application Deployment (web + backend) and Service |
| `https.yaml` | cert-manager Issuer and Certificate, and the public Ingress |

## Deploy from nothing

Prerequisites: the `oc` CLI logged in to Rahti, a project (its description must name your CSC
project number), images published to GHCR by CI, a domain you control, and the trained model files in
`ml/artifacts/` (they are not in Git). Replace
`securepay.samirbk.dev` in `app.yaml` and `https.yaml` if you use another name. The files
assume a project called `securepay`: the database host is `postgres.securepay.svc`.

Run everything from the repository root.

**1. Secrets.** Values are generated on the spot and stay out of Git.

```sh
oc project securepay
oc create secret generic db-admin     --from-literal=password="$(openssl rand -hex 24)"
oc create secret generic db-migration --from-literal=password="$(openssl rand -hex 24)"
oc create secret generic db-runtime   --from-literal=password="$(openssl rand -hex 24)"
oc create secret generic jwt          --from-literal=secret="$(openssl rand -base64 32)"
```

**2. Database.**

```sh
oc apply -f infrastructure/rahti/postgres.yaml
oc rollout status deployment/postgres
oc create configmap db-setup-sql --from-file=backend/scripts/provision-database.sql
oc apply -f infrastructure/rahti/db-setup-job.yaml
oc wait --for=condition=complete job/db-setup --timeout=180s
```

The setup job deliberately fails if the roles or database already exist.

**3. Schema.**

```sh
oc apply -f infrastructure/rahti/migrate-job.yaml
oc wait --for=condition=complete job/db-migrate --timeout=300s
```

**4. Administrator.** Choose your own login email. The password is read without being shown
and is never written to a file.

```sh
oc apply -f infrastructure/rahti/admin-tool.yaml
oc wait --for=condition=Ready pod/admin-tool --timeout=180s
python3 -c 'import getpass,json; print(json.dumps({"firstName":"Demo","lastName":"Admin","email":"admin@example.com","password":getpass.getpass("New admin password: "),"reason":"Initial administrator for the demo"}))' \
  | oc exec -i admin-tool -- java -jar /app/application.jar provision-admin
oc delete pod admin-tool
```

**5. Kafka.**

```sh
oc create secret generic kafka-backend --from-literal=password="$(openssl rand -hex 24)"
oc create secret generic kafka-fraud   --from-literal=password="$(openssl rand -hex 24)"
oc create configmap kafka-config \
  --from-file=start.sh=infrastructure/rahti/kafka-start.sh \
  --from-file=setup.sh=infrastructure/rahti/kafka-setup.sh
oc apply -f infrastructure/rahti/kafka.yaml
oc rollout status deployment/kafka --timeout=300s
oc exec deployment/kafka -c kafka -- sh /config/setup.sh
```

**6. Fraud service database.**

```sh
oc create secret generic db-risk-app       --from-literal=password="$(openssl rand -hex 24)"
oc create secret generic db-risk-migration --from-literal=password="$(openssl rand -hex 24)"
oc create configmap risk-setup-sql --from-file=infrastructure/rahti/risk-setup.sql
oc apply -f infrastructure/rahti/risk-setup-job.yaml
oc wait --for=condition=complete job/risk-setup --timeout=180s
oc apply -f infrastructure/rahti/risk-migrate-job.yaml
oc wait --for=condition=complete job/risk-migrate --timeout=300s
```

**7. Model and fraud service.** The two checksums printed must equal the values pinned in
`fraud.yaml`; the service refuses to load anything else.

```sh
oc apply -f infrastructure/rahti/model-upload.yaml
oc wait --for=condition=Ready pod/model-upload --timeout=180s
oc cp ml/artifacts/fraud_model.joblib model-upload:/models/model.joblib
oc cp ml/artifacts/model_metadata.json model-upload:/models/metadata.json
oc exec model-upload -- sha256sum /models/model.joblib /models/metadata.json
oc delete pod model-upload
oc apply -f infrastructure/rahti/fraud.yaml
oc rollout status deployment/fraud --timeout=300s
```

**8. Application.**

`app.yaml` has fraud-checked transfers switched on, so transfers return 503 until step 10.


```sh
oc create configmap nginx-conf --from-file=nginx.conf=infrastructure/rahti/nginx.conf
oc apply -f infrastructure/rahti/app.yaml
oc rollout status deployment/securepay --timeout=400s
```

**9. Public address.** First add a DNS `CNAME` from your hostname to
`router-default.apps.2.rahti.csc.fi` and wait for it to resolve. Then:

```sh
oc apply -f infrastructure/rahti/https.yaml
oc wait --for=condition=Ready certificate/securepay --timeout=300s
curl -sS -o /dev/null -w '%{http_code}\n' https://securepay.samirbk.dev
```

cert-manager renews the certificate automatically.

**10. Switch to fraud-checked transfers.** This is permanent: no setting restores
synchronous posting. On a database that already holds data, take a backup first (see below).

```sh
oc create configmap cutover-sql --from-file=infrastructure/rahti/cutover.sql
oc apply -f infrastructure/rahti/cutover-job.yaml
oc wait --for=condition=complete job/fraud-cutover --timeout=180s
oc logs job/fraud-cutover
```

The log must end with `ASYNCHRONOUS | demo-v1`.

## Backup and restore

Nothing backs up automatically. A dump contains password hashes, so keep it out of the
repository.

```sh
oc exec deployment/postgres -- pg_dump -U postgres -Fc securepay > ~/securepay.dump
```

To restore, which discards everything recorded since the dump:

```sh
oc scale deployment/securepay --replicas=0
oc exec -i deployment/postgres -- pg_restore -U postgres -d postgres --clean --create --exit-on-error < ~/securepay.dump
oc scale deployment/securepay --replicas=1
```

Restoring a dump taken before the cutover also returns the database to synchronous mode.
Then remove `TRANSFER_ASYNC_ENABLED` and `TRANSFER_FRAUD_POLICY_VERSION` from `app.yaml` and
apply it. This was rehearsed locally, not on Rahti. Only the payment database is covered:
Kafka and `securepay_risk` keep what they recorded after the dump.

## Settings that matter

- `SERVER_SSL_ENABLED=false`: the `deployment` profile declares `server.ssl.*` properties,
  which makes Spring Boot switch TLS on and fail without a key store. TLS ends at the router,
  and the backend listens only on `127.0.0.1` inside the pod.
- `AUTH_ALLOWED_ORIGINS` must be exactly the public `https://` origin, or sign-in returns 403.
- `API_AUTH_PER_MINUTE=120` and `API_REQUESTS_PER_MINUTE=3000`: the limiter keys on the socket
  peer, which is always Nginx, so **all visitors share these budgets**. One busy visitor can
  exhaust them, and the higher sign-in limit allows more password guesses. Use a strong,
  unique administrator password.
- Containers run as non-root with read-only root filesystems; `emptyDir` volumes provide the
  only scratch space. The CI configuration scan blocks manifests without this.
- Rahti requires at least `50m` CPU per container and a CPU limit at most five times the
  request.

## Releasing a new version

1. Merge to `main` and wait for CI to publish the images.
2. Change the `sha-<commit>` tag in `app.yaml`, `fraud.yaml`, `migrate-job.yaml`,
   `risk-migrate-job.yaml` and `admin-tool.yaml`.
3. If there are new migrations: `oc delete job db-migrate`, apply `migrate-job.yaml` and wait
   for it to complete.
4. For new fraud service migrations: `oc delete job risk-migrate` and apply
   `risk-migrate-job.yaml`.
5. `oc apply -f infrastructure/rahti/app.yaml -f infrastructure/rahti/fraud.yaml`

For an Nginx change, recreate the `nginx-conf` ConfigMap and run
`oc rollout restart deployment/securepay`. A `subPath` mount does not update by itself.

## Limitations

- **No automatic backups.** Deleting a volume or the project loses its data.
- **Held payments need the private administrator**, within five minutes of the transfer.
  After that, approval can no longer complete it. No money moves while it waits.
- One replica of each component, so restarts cause short outages.
- Registration is open to anyone with the link.
- No load, restore or penetration testing has been done. This is a demo, not a
  production-qualified deployment.
- The demo depends on the CSC project staying active.
- The fraud image carries reviewed, unfixed Debian findings whose exceptions expire on
  22 January 2027, after which CI stops publishing images; see [security exceptions](security-exceptions.md). The Rahti manifest keeps the conditions they
  assume (non-root, no capabilities or privilege escalation, read-only root filesystem and
  model mount, PostgreSQL only), except that Rahti assigns the user ID instead of 10001.
  This compares the manifest; it is not a new security review.
