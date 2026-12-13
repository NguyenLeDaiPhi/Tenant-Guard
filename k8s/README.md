# TenantGuard Kubernetes

The base contains Auth, Tenant, and Order Services with Prometheus and Grafana.
For a production deployment, use the production overlay so the Auth Service image
is pinned to an immutable GHCR tag:

```sh
kubectl apply -k k8s/overlays/production
```

Before applying, replace `sha-RELEASE_REQUIRED` in
`k8s/overlays/production/kustomization.yaml` with the full commit tag published
by the Auth Service workflow (`sha-<40-character-git-sha>`). Commit that release
configuration update, then apply it. The workflow does not update Kubernetes or
deploy automatically. To roll back, restore the previous immutable SHA tag and
apply the overlay again.

The Auth image is published as
`ghcr.io/nguyenledaiphi/tenant-guard/auth-service:sha-<40-character-git-sha>`.
The workflow runs Maven verification and a non-publishing Docker build on pull
requests; only a successful push to `main` can publish an image.

The Auth package does not exist until the first successful main-branch publish;
new GHCR packages are private by default. Before deployment, create the
`ghcr-auth-service-pull` Secret in `tenantguard-app` using the cluster's approved
secret-management process and a GitHub classic personal access token with
read-only `read:packages` access. For example, replacing the quoted placeholders
with values supplied securely to the command:

```powershell
kubectl -n tenantguard-app create secret docker-registry ghcr-auth-service-pull `
  --docker-server=ghcr.io `
  --docker-username="GITHUB_USERNAME" `
  --docker-password="READ_PACKAGES_PAT" `
  --docker-email="EMAIL_ADDRESS"
```

Do not commit the token. If you explicitly make the GHCR package public, remove
the `imagePullSecrets` entry from the Auth Deployment; no registry credentials
are then needed by Kubernetes.

Before applying, also provision the cluster dependencies and Secrets described in each service's README:

- [Auth Service](base/auth-service)
- [Tenant Service](base/tenant-service)
- [Order Service](base/order-service)
- [Observability](base/observability)

In particular, provision the Auth JWT key Secret, database credentials for each service, Order/RabbitMQ credentials, and the Grafana admin password through the approved cluster secret-management system. The manifests deliberately do not contain secret values.

The base expects PostgreSQL at `postgres.tenantguard-data.svc.cluster.local:5432`, RabbitMQ at `rabbitmq:5672`, and an NGINX Ingress controller with the `tenantguard-tls` Secret for `tenantguard.local`. Update the ConfigMaps if your cluster uses different endpoints or JWT issuer values.

Build and make the Order Service image available to the cluster before deploying:

```sh
docker build -t tenantguard/order-service:latest ./services/order-service
```

Prometheus discovers only the three service endpoints exposing the internal `management` port. Grafana is available through port-forwarding; neither observability UI is published through Ingress.
