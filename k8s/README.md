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
refer to the same `ghcr-auth-service-pull` Secret because one read-only package
token for this owner can be used to pull all three private packages. This
runtime pull credential is separate from CI publishing, which uses
`GITHUB_TOKEN`. Create the Secret in
`tenantguard-app` with a GitHub token authorized for `read:packages` and access
to these packages. Do not commit the token or Secret manifest. If all packages
are confirmed public, remove the `imagePullSecrets` entries from the three
Deployments instead.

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

All required Secrets must be created in `tenantguard-app`; Secrets are not
committed in this repository:

| Secret | Required keys |
|---|---|
| `ghcr-auth-service-pull` | Docker registry auth for `ghcr.io` |
| `postgres-admin-credentials` (Minikube only) | `POSTGRES_PASSWORD` |
| `auth-service-db-credentials` | `DB_USERNAME`, `DB_PASSWORD` |
| `auth-service-jwt-keys` | `AUTH_JWT_PRIVATE_KEY_BASE64`, `AUTH_JWT_PUBLIC_KEY_BASE64` |
| `auth-service-mail-credentials` | `MAIL_USERNAME`, `MAIL_PASSWORD` (required with the current `MAIL_SMTP_AUTH=true` setting) |
| `tenant-service-db-credentials` | `TENANT_DB_USERNAME`, `TENANT_DB_PASSWORD`, `TENANT_MIGRATION_USERNAME`, `TENANT_MIGRATION_PASSWORD` |
| `tenant-internal-service-credentials` | `TENANT_INTERNAL_SERVICE_TOKEN` |
| `tenant-service-rabbitmq-credentials` | `RABBITMQ_USERNAME`, `RABBITMQ_PASSWORD` |
| `tenant-service-mail-credentials` | `MAIL_USERNAME`, `MAIL_PASSWORD` (required with the current `MAIL_SMTP_AUTH=true` setting) |
| `order-service-credentials` | `ORDER_DB_USERNAME`, `ORDER_DB_PASSWORD`, `ORDER_MIGRATION_USERNAME`, `ORDER_MIGRATION_PASSWORD`, `ORDER_INTERNAL_SECRET`, `RABBITMQ_USERNAME`, `RABBITMQ_PASSWORD` |
| `observability-grafana-credentials` | `admin-password` |

The Tenant and Order Services must receive the same
`TENANT_INTERNAL_SERVICE_TOKEN`: Order forwards it as `X-Service-Token` when it
asks Tenant Service for an access decision.
The RabbitMQ username and password in `tenant-service-rabbitmq-credentials`
must match the corresponding values in `order-service-credentials`.
For Minikube's PostgreSQL bootstrap, set `TENANT_DB_USERNAME` to
`tenant_service`, `TENANT_MIGRATION_USERNAME` to `tenant_service_migrator`,
`ORDER_DB_USERNAME` to `order_service`, and `ORDER_MIGRATION_USERNAME` to
`order_service_migrator`.
PostgreSQL's initialization script runs only when its data volume is empty;
changing a Secret later does not rotate existing database passwords.

Use the following helper after securely loading the named variables from your
secret manager. It refuses to create a Secret with missing/empty values and
applies updates without deleting existing objects. Secret values are passed to
the local `kubectl` process; follow your organization's process for shell
process visibility and workstation handling.

```powershell
function Set-TenantGuardSecretFromEnvironment {
  param([string]$Name, [string[]]$Keys)
  $kubectlArgs = @("create", "secret", "generic", $Name, "-n", "tenantguard-app")
  foreach ($key in $Keys) {
    $value = [Environment]::GetEnvironmentVariable($key)
    if ([string]::IsNullOrWhiteSpace($value)) {
      throw "Load the required secret value for $key first."
    }
    $kubectlArgs += "--from-literal=$key=$value"
  }
  $kubectlArgs += @("--dry-run=client", "-o", "yaml")
  & kubectl @kubectlArgs | kubectl apply -f -
  if ($LASTEXITCODE -ne 0) { throw "Failed to apply Secret $Name." }
}

kubectl apply -f .\k8s\base\tenant-service\namespace.yaml
if ($LASTEXITCODE -ne 0) { throw "Namespace setup failed." }

Set-TenantGuardSecretFromEnvironment "auth-service-db-credentials" @("DB_USERNAME", "DB_PASSWORD")
if ([string]::IsNullOrWhiteSpace($env:POSTGRES_ADMIN_PASSWORD)) {
  throw "Load POSTGRES_ADMIN_PASSWORD securely first."
}
kubectl create secret generic postgres-admin-credentials -n tenantguard-app `
  --from-literal="POSTGRES_PASSWORD=$($env:POSTGRES_ADMIN_PASSWORD)" `
  --dry-run=client -o yaml | kubectl apply -f -
if ($LASTEXITCODE -ne 0) { throw "PostgreSQL Secret creation failed." }
Set-TenantGuardSecretFromEnvironment "auth-service-jwt-keys" @("AUTH_JWT_PRIVATE_KEY_BASE64", "AUTH_JWT_PUBLIC_KEY_BASE64")
Set-TenantGuardSecretFromEnvironment "auth-service-mail-credentials" @("MAIL_USERNAME", "MAIL_PASSWORD")
Set-TenantGuardSecretFromEnvironment "tenant-service-db-credentials" @("TENANT_DB_USERNAME", "TENANT_DB_PASSWORD", "TENANT_MIGRATION_USERNAME", "TENANT_MIGRATION_PASSWORD")
Set-TenantGuardSecretFromEnvironment "tenant-internal-service-credentials" @("TENANT_INTERNAL_SERVICE_TOKEN")
Set-TenantGuardSecretFromEnvironment "tenant-service-rabbitmq-credentials" @("RABBITMQ_USERNAME", "RABBITMQ_PASSWORD")
Set-TenantGuardSecretFromEnvironment "tenant-service-mail-credentials" @("MAIL_USERNAME", "MAIL_PASSWORD")
Set-TenantGuardSecretFromEnvironment "order-service-credentials" @("ORDER_DB_USERNAME", "ORDER_DB_PASSWORD", "ORDER_MIGRATION_USERNAME", "ORDER_MIGRATION_PASSWORD", "ORDER_INTERNAL_SECRET", "RABBITMQ_USERNAME", "RABBITMQ_PASSWORD")
if ([string]::IsNullOrWhiteSpace($env:GRAFANA_ADMIN_PASSWORD)) {
  throw "Load GRAFANA_ADMIN_PASSWORD securely first."
}
kubectl create secret generic observability-grafana-credentials -n tenantguard-app `
  --from-literal="admin-password=$($env:GRAFANA_ADMIN_PASSWORD)" `
  --dry-run=client -o yaml | kubectl apply -f -
if ($LASTEXITCODE -ne 0) { throw "Grafana Secret creation failed." }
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

2. Load the GHCR pull Secret and application/Grafana Secrets using the commands
   above. Verify names and keys without printing Secret values:

   ```powershell
   kubectl get secrets -n tenantguard-app
   ```

3. Render the Minikube overlay, then apply it:

   ```powershell
   kubectl kustomize .\k8s\overlays\minikube
   if ($LASTEXITCODE -ne 0) { throw "Kustomize rendering failed." }

   kubectl apply -k .\k8s\overlays\minikube
   if ($LASTEXITCODE -ne 0) { throw "Kubernetes apply failed." }
   ```

4. Wait for rollout and inspect pods, StatefulSets, PVCs, and recent events:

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

5. If any pod is not Ready, inspect the specific pod and its events before
   retrying:

   ```powershell
   kubectl describe pod -n tenantguard-app <pod-name>
   kubectl logs -n tenantguard-app deployment/<deployment-name> --all-containers
   ```

6. Check service health with port-forwarding. Run each `kubectl port-forward`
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
