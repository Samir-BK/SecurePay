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
    API -->|TLS verify-full| DB[(PostgreSQL 17 + 2 GiB volume)]
```

| Deployed | Not deployed |
| --- | --- |
| Web app, API, PostgreSQL, automatic Let's Encrypt certificate | Kafka, fraud service, risk database, monitoring |

Transfers are therefore processed synchronously. Asynchronous admission stays disabled and no
fraud policy exists. The fraud flow and review screens are demonstrated by the
[isolated verification harness](phase-8-integration-review.md), not by this site.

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
project number), images published to GHCR by CI, and a domain you control. Replace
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

**5. Application.**

```sh
oc create configmap nginx-conf --from-file=nginx.conf=infrastructure/rahti/nginx.conf
oc apply -f infrastructure/rahti/app.yaml
oc rollout status deployment/securepay --timeout=400s
```

**6. Public address.** First add a DNS `CNAME` from your hostname to
`router-default.apps.2.rahti.csc.fi` and wait for it to resolve. Then:

```sh
oc apply -f infrastructure/rahti/https.yaml
oc wait --for=condition=Ready certificate/securepay --timeout=300s
curl -sS -o /dev/null -w '%{http_code}\n' https://securepay.samirbk.dev
```

cert-manager renews the certificate automatically.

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
2. Change the `sha-<commit>` tag in `app.yaml`, `migrate-job.yaml` and `admin-tool.yaml`.
3. If there are new migrations: `oc delete job db-migrate`, apply `migrate-job.yaml` and wait
   for it to complete.
4. `oc apply -f infrastructure/rahti/app.yaml`

For an Nginx change, recreate the `nginx-conf` ConfigMap and run
`oc rollout restart deployment/securepay`. A `subPath` mount does not update by itself.

## Limitations

- **No backups.** Deleting the `postgres-data` volume or the project loses all data.
- One replica of each component, so restarts cause short outages.
- Registration is open to anyone with the link.
- No load, restore or penetration testing has been done. This is a demo, not a
  production-qualified deployment.
- The demo depends on the CSC project staying active.
- Image vulnerability exceptions for the (undeployed) fraud image expire on 22 January 2027;
  see [security exceptions](security-exceptions.md).
