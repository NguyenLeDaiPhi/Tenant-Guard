# TenantGuard Kubernetes

The production overlay deploys Auth, Tenant, and Order Services plus Prometheus
and Grafana in `tenantguard-app`; it expects PostgreSQL and RabbitMQ to be
external. The Minikube overlay also deploys PostgreSQL and RabbitMQ as
single-replica StatefulSets backed by PVCs. Minikube's default StorageClass
stores those volumes on the cluster node, suitable for local development but
not node-failure recovery or production database HA.

## CI image publication and deployment

The [Auth](../.github/workflows/auth-service-ci.yml),
[Tenant](../.github/workflows/tenant-service-ci.yml), and
[Order](../.github/workflows/order-service-ci.yml) workflows publish these
images:

| Service | GHCR image | Tag format |
|---|---|---|
| Auth | `ghcr.io/nguyenledaiphi/tenant-guard/auth-service` | `sha-` plus the full 40-character commit SHA |
| Tenant | `ghcr.io/nguyenledaiphi/tenant-guard/tenant-service` | `sha-` plus the full 40-character commit SHA |
| Order | `ghcr.io/nguyenledaiphi/tenant-guard/order-service` | `sha-` plus the full 40-character commit SHA |

Each workflow runs Maven `clean verify` and builds the service image before its
publish job. Only a push to `main` can publish; pull requests run verification
and an unpublished image build. The publish jobs use the automatically
generated `GITHUB_TOKEN`, with `packages: write` limited to those jobs. They do
not require a PAT or additional repository secret. No `latest` tag is
published. Workflow reruns skip publishing to avoid pushing an existing commit
tag again; if a first publish fails, fix the cause and publish from a new
`main` commit.

The publisher records the registry-returned digest in the job output and
summary. A commit-SHA tag is a useful unique naming convention, not a
technical immutability guarantee. Enable tag immutability in package controls
if available; otherwise treat tags as mutable and deploy by digest.
In each GHCR package's Actions access settings, grant this repository the
write access required by its `GITHUB_TOKEN` publish job.

The Docker contexts are each service directory (`services/auth-service`,
`services/tenant-service`, and `services/order-service`) with that directory's
Dockerfile. These multi-stage Dockerfiles copy their own Maven wrapper, `.mvn`,
POM, and `src`, so using the repository root as the build context is
unnecessary.

### Promote a published image

After a successful `main` publishing run, copy each service's digest from its
publish-job summary. In the desired overlay's `images` entries, replace
`newTag` with that exact `digest` value. Do not invent or copy a digest from a
different package path. Render the overlay and confirm the resulting image
references end in `@sha256:...` before applying:

```powershell
kubectl kustomize .\k8s\overlays\minikube
kubectl apply -k .\k8s\overlays\minikube
```

For production, use `.\k8s\overlays\production` instead. To roll back, restore
the previous known-good digest values in that overlay and apply it again; keep
the corresponding package versions available in GHCR.

The checked-in overlay tags are the last known release's SHA tags. Tenant and
Order are moving to new canonical GHCR package paths, so those paths must be
published successfully by the updated workflows before those versions can be
pulled. Promote the newly returned digests before treating the updated
Kubernetes references as deployable.

## GHCR credentials

GHCR packages are private unless explicitly made public. Kubernetes Deployments
in the shared base/production configuration refer to the same
`ghcr-auth-service-pull` Secret because one read-only package token for this
owner can pull all three private packages. This runtime pull credential is
separate from CI publishing, which uses `GITHUB_TOKEN`. For private packages,
create the Secret in `tenantguard-app` with a GitHub token authorized for
`read:packages` and access to these packages. Do not commit the token or Secret
manifest.

The Minikube overlay removes those image-pull-secret references. The supplied
Minikube events show successful Auth, Tenant, and Order image pulls after the
kubelet warned that the Secret was unavailable, which indicates those exact
images were retrievable without that Secret in that cluster. If a replacement
tag fails anonymous pulls, verify the package visibility and create the GHCR
Secret before deploying that tag.

For PowerShell, first load `GHCR_USERNAME` and `GHCR_READ_PACKAGES_PAT` from an
approved secret manager into the current session, then run:

```powershell
if ([string]::IsNullOrWhiteSpace($env:GHCR_USERNAME) -or
    [string]::IsNullOrWhiteSpace($env:GHCR_READ_PACKAGES_PAT)) {
  throw "Load GHCR_USERNAME and GHCR_READ_PACKAGES_PAT securely first."
}

kubectl -n tenantguard-app create secret docker-registry ghcr-auth-service-pull `
  --docker-server=ghcr.io `
  --docker-username="$env:GHCR_USERNAME" `
  --docker-password="$env:GHCR_READ_PACKAGES_PAT" `
  --dry-run=client -o yaml | kubectl apply -f -
if ($LASTEXITCODE -ne 0) { throw "GHCR image-pull Secret creation failed." }
```

## Required configuration

In the Minikube overlay, the app Services connect to PostgreSQL and RabbitMQ
inside `tenantguard-app`. The production overlay retains the external
PostgreSQL DNS name in its ConfigMaps. StatefulSets and monitoring workloads
use PVCs, so ensure a default StorageClass (or a configured class) is available:

```powershell
kubectl get nodes
kubectl get storageclass
```

Prometheus discovers only Auth, Tenant, and Order Services in `tenantguard-app`
whose port is named `management` (9090). The manifests contain those Service
ports and the namespace-scoped discovery RBAC. Grafana reads Prometheus from
`http://prometheus:9090`. Both monitoring PVCs require a default StorageClass
or a configured class. Grafana requires a Secret with key `admin-password`.

The Minikube overlay requires the following Secrets in `tenantguard-app`.
The included script prompts for values without saving them to files:

| Secret | Keys | Consumed by | Purpose |
|---|---|---|---|
| `postgres-admin-credentials` | `POSTGRES_PASSWORD` | PostgreSQL | Password for the PostgreSQL `postgres` administrator role. |
| `auth-service-db-credentials` | `DB_USERNAME`, `DB_PASSWORD` | Auth Service, PostgreSQL bootstrap | Auth application's PostgreSQL role and password. |
| `auth-service-jwt-keys` | `AUTH_JWT_PRIVATE_KEY_BASE64`, `AUTH_JWT_PUBLIC_KEY_BASE64` | Auth Service | Existing, matching JWT RSA private/public key pair. |
| `auth-service-mail-credentials` | `MAIL_USERNAME`, `MAIL_PASSWORD` | Auth Service | SMTP authentication. Env references are optional, but checked-in config enables SMTP authentication. |
| `tenant-service-db-credentials` | `TENANT_DB_USERNAME`, `TENANT_DB_PASSWORD`, `TENANT_MIGRATION_USERNAME`, `TENANT_MIGRATION_PASSWORD` | Tenant Service, PostgreSQL bootstrap | Runtime and migration PostgreSQL roles/passwords. |
| `tenant-internal-service-credentials` | `TENANT_INTERNAL_SERVICE_TOKEN` | Tenant Service, Order Service | Shared internal service authentication token. |
| `tenant-service-rabbitmq-credentials` | `RABBITMQ_USERNAME`, `RABBITMQ_PASSWORD` | Tenant Service, RabbitMQ | Broker user credentials. Must equal the values in `order-service-credentials`. |
| `tenant-service-mail-credentials` | `MAIL_USERNAME`, `MAIL_PASSWORD` | Tenant Service | SMTP authentication. Env references are optional, but checked-in config enables SMTP authentication. |
| `order-service-credentials` | `ORDER_DB_USERNAME`, `ORDER_DB_PASSWORD`, `ORDER_MIGRATION_USERNAME`, `ORDER_MIGRATION_PASSWORD`, `ORDER_INTERNAL_SECRET`, `RABBITMQ_USERNAME`, `RABBITMQ_PASSWORD` | Order Service, PostgreSQL bootstrap | Order runtime/migration DB roles, internal API secret, and shared RabbitMQ credentials. |
| `observability-grafana-credentials` | `admin-password` | Grafana | Grafana administrator password. |
| `ghcr-auth-service-pull` | Docker registry auth data | Auth, Tenant, Order in production | GHCR pull authentication only if packages are private. The Minikube overlay removes these references. |
| `tenantguard-tls` | `tls.crt`, `tls.key` | Tenant Service Ingress | Optional TLS certificate and private key when enabling the Ingress. Create separately from your certificate files. |

PostgreSQL initialization runs only for an empty data directory. On an
initialized PVC, the `POSTGRES_PASSWORD` Secret does not change the existing
`postgres` role password, nor do changes to application Secrets rotate the
existing application role passwords. The script asks you to confirm existing
data and to supply passwords that already match those roles. On a new PVC, the
bootstrap scripts create/update the Auth, Tenant, and Order roles from the
provided values. Do not delete a PVC to resolve a credential mismatch.

RabbitMQ's default user/password are used only during initial broker setup.
For an initialized RabbitMQ PVC, enter the existing broker credentials; merely
changing the Secret will not rotate the persisted broker user.

The script uses the existing JWT key pair; it does not generate replacement
keys. Enter Base64-encoded DER: PKCS#8 for the private key and X.509
SubjectPublicKeyInfo for the public key. It checks that both are valid
2048-bit-or-larger RSA keys with the same modulus. The
`TENANT_INTERNAL_SERVICE_TOKEN` must be entered once because both Tenant and
Order reference the same Secret.

Create and validate the Minikube Secrets using Windows PowerShell 5.1 or
PowerShell 7. The script checks that Minikube is running and selected, creates
the namespace if necessary, reads sensitive values with `Read-Host
-AsSecureString`, and streams Secret manifests to `kubectl apply -f -`. It
does not write credential files or print decoded values. SMTP credentials are
prompted by default; use `-SkipSmtpCredentials` only if you accept that email
authentication will not work until valid SMTP credentials are configured.
Existing Secrets are not overwritten unless you explicitly use
`-ReplaceExisting` and type the confirmation word. Existing PVCs trigger
credential consistency warnings and confirmation prompts.

```powershell
.\k8s\scripts\create-minikube-secrets.ps1

# Later, verify existing Secrets without changing them:
.\k8s\scripts\create-minikube-secrets.ps1 -ValidateOnly

# Only after reviewing data/credential consistency, explicitly replace:
.\k8s\scripts\create-minikube-secrets.ps1 -ReplaceExisting
```

### Reconcile existing PostgreSQL roles

The PostgreSQL Docker entrypoint runs its bootstrap scripts only when the data
directory is empty. An existing PVC can therefore contain database tables but
not the Auth, Tenant, or Order application/migration roles. In that state,
Kubernetes Secrets exist but application authentication still fails.

Use the read-only check first. It verifies the current Secret keys and reports
missing application/migration roles without changing the database:

```powershell
.\k8s\scripts\reconcile-minikube-postgres.ps1
```

If the check reports missing roles, review the existing database state. The
reconciliation script runs the repository's targeted application/migration role
SQL against the current PVC, using the passwords already loaded into the
PostgreSQL pod from Kubernetes Secrets. It creates only missing roles and does
not alter passwords for roles that already exist. It does not delete the PVC or
namespace. It requires an explicit confirmation and then validates password
authentication for the Auth, Tenant, and Order runtime/migration roles:

```powershell
.\k8s\scripts\reconcile-minikube-postgres.ps1 -ConfirmReconciliation
```

Type `RECONCILE` when prompted. If Kubernetes Secrets were changed, restart
the PostgreSQL StatefulSet before reconciliation so the pod receives the
current Secret values:

```powershell
kubectl rollout restart statefulset/postgres -n tenantguard-app
kubectl rollout status statefulset/postgres -n tenantguard-app --timeout=180s
```

Create `tenantguard-tls` in `tenantguard-app` from your local certificate and
private key if using the Tenant Service Ingress:

```powershell
kubectl -n tenantguard-app create secret tls tenantguard-tls `
  --cert="C:\secure-path\tenantguard.crt" `
  --key="C:\secure-path\tenantguard.key"
```

## Minikube deployment and verification

1. Start/select Minikube, enable Ingress if needed, and confirm the node and
   default StorageClass:

   ```powershell
   minikube start
   kubectl config use-context minikube
   kubectl get nodes
   minikube addons enable ingress
   kubectl get storageclass
   ```

   Do not continue unless the node is `Ready` and a default StorageClass is
   available. Minikube's `standard` StorageClass dynamically provisions local
   node-backed PVCs.

2. Create and validate application/Grafana Secrets using the script above. A
   GHCR pull Secret is not needed for the current Minikube overlay based on the
   successful unauthenticated pulls shown in the supplied events. The script
   validates all required Secret keys and checks any live workload Secret
   references without printing values:

   ```powershell
   .\k8s\scripts\create-minikube-secrets.ps1
   .\k8s\scripts\create-minikube-secrets.ps1 -ValidateOnly
   kubectl get secrets -n tenantguard-app
   ```

   The supplied `CreateContainerConfigError` events explicitly report missing
   `auth-service-db-credentials`, `tenant-service-db-credentials`, and
   `order-service-credentials`. Those are required `secretKeyRef`s, not image
   pull failures. If Grafana also reports `CreateContainerConfigError`, check
   for `observability-grafana-credentials` with the `admin-password` key. The
   PostgreSQL StatefulSet also consumes the database Secrets plus
   `postgres-admin-credentials`; RabbitMQ consumes
   `tenant-service-rabbitmq-credentials`. Create all of them with real values
   matching the database roles and broker before expecting workloads to start.
   Do not create empty placeholder Secrets: a present but incorrect password
   only moves the failure to application/database authentication. PostgreSQL's
   init scripts run only when its data directory is empty, so never remove its
   PVC to rotate or repair credentials.

   To inspect which keys exist without printing secret contents:

   ```powershell
   kubectl describe secret auth-service-db-credentials -n tenantguard-app
   kubectl describe secret tenant-service-db-credentials -n tenantguard-app
   kubectl describe secret order-service-credentials -n tenantguard-app
   kubectl describe secret postgres-admin-credentials -n tenantguard-app
   kubectl describe secret tenant-service-rabbitmq-credentials -n tenantguard-app
   ```

   The script prompts for values and intentionally refuses to fabricate them.

3. Render the Minikube overlay, then apply it:

   ```powershell
   kubectl kustomize .\k8s\overlays\minikube
   if ($LASTEXITCODE -ne 0) { throw "Kustomize rendering failed." }

   kubectl apply -k .\k8s\overlays\minikube
   if ($LASTEXITCODE -ne 0) { throw "Kubernetes apply failed." }
   ```

4. Restart the workloads after creating previously missing Secrets, then wait
   for rollout. This restarts pods but does not delete PVCs or database data:

   ```powershell
   kubectl rollout restart deployment/auth-service deployment/tenant-service deployment/order-service deployment/grafana -n tenantguard-app
   if ($LASTEXITCODE -ne 0) { throw "Deployment restart failed." }
   kubectl rollout restart statefulset/postgres statefulset/rabbitmq -n tenantguard-app
   if ($LASTEXITCODE -ne 0) { throw "StatefulSet restart failed." }
   ```

5. Wait for rollout and inspect pods, StatefulSets, PVCs, and recent events:

   ```powershell
   kubectl rollout status statefulset/postgres -n tenantguard-app --timeout=180s
   kubectl rollout status statefulset/rabbitmq -n tenantguard-app --timeout=180s
   kubectl rollout status deployment/auth-service -n tenantguard-app --timeout=180s
   kubectl rollout status deployment/tenant-service -n tenantguard-app --timeout=180s
   kubectl rollout status deployment/order-service -n tenantguard-app --timeout=180s
   kubectl rollout status deployment/prometheus -n tenantguard-app --timeout=180s
   kubectl rollout status deployment/grafana -n tenantguard-app --timeout=180s
   kubectl get pods,statefulsets,services,endpoints,pvc -n tenantguard-app
   kubectl get events -n tenantguard-app --sort-by=.lastTimestamp |
     Select-Object -Last 30
   ```

6. If any pod is not Ready, inspect the specific pod and its events before
   retrying:

   ```powershell
   kubectl describe pod -n tenantguard-app <pod-name>
   kubectl logs -n tenantguard-app deployment/<deployment-name> --all-containers
   ```

7. Check service health with port-forwarding. Run each `kubectl port-forward`
   in one PowerShell window, leave it running, and execute the health request
   from a second window:

   ```powershell
   kubectl port-forward -n tenantguard-app svc/auth-service 18081:8081 19090:9090
   ```

   ```powershell
   Invoke-RestMethod http://localhost:19090/actuator/health/readiness
   Invoke-RestMethod http://localhost:18081/.well-known/jwks.json
   ```

   ```powershell
   kubectl port-forward -n tenantguard-app svc/tenant-service 18082:8082 19091:9090
   ```

   ```powershell
   Invoke-RestMethod http://localhost:19091/actuator/health/readiness
   ```

   ```powershell
   kubectl port-forward -n tenantguard-app svc/order-service 18083:8083 19092:9090
   ```

   ```powershell
   Invoke-RestMethod http://localhost:19092/actuator/health/readiness
   ```

   ```powershell
   kubectl port-forward -n tenantguard-app svc/grafana 3000:3000
   ```

   ```powershell
   kubectl port-forward -n tenantguard-app svc/prometheus 9090:9090
   ```

   Open Grafana at `http://localhost:3000` and Prometheus at
   `http://localhost:9090`. Confirm the three application targets are `UP` in
   Prometheus before relying on the Grafana service dashboard.

The manifests preserve the existing application probes, security contexts,
resource limits, and network configuration. In Minikube, PostgreSQL and
RabbitMQ data is kept on the node through PVCs, not in the container filesystem.
Deleting the PVCs or destroying the Minikube node removes that data. Deployment
success must be judged from the target cluster's rollout, pod events, bound
PVCs, ready endpoints, and health responses; rendering or `kubectl apply` alone
is not a successful deployment.
