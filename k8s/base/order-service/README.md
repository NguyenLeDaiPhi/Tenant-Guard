# Order Service Kubernetes Base

The [Order Service workflow](../../../.github/workflows/order-service-ci.yml) runs `clean verify` on pull requests and publishes `ghcr.io/nguyenledaiphi/order-service` on pushes to `main`, tagged with both `sha-<commit>` and `latest`. To build locally instead:

```sh
docker build -t tenantguard/order-service:latest ./services/order-service
kubectl apply -k k8s/base/order-service
```

For Minikube or another cluster that cannot pull the GHCR package, build locally, load the image into the cluster, and change `deployment.yaml` to use that local image with `imagePullPolicy: IfNotPresent`.
If the GHCR package is private, configure an image-pull Secret for the namespace and attach it to the Deployment.

The base expects these cluster dependencies:

- Namespace `tenantguard-app` and Auth Service reachable at `auth-service:8081`.
- PostgreSQL reachable at `postgres.tenantguard-data.svc.cluster.local:5432`.
- RabbitMQ reachable at `rabbitmq:5672` from `tenantguard-app`.
- The existing Auth and Tenant Service Kubernetes credentials/configuration.

Create `order-service-credentials` in `tenantguard-app` using the cluster's approved secret-management process. It must contain `ORDER_DB_USERNAME`, `ORDER_DB_PASSWORD`, `ORDER_MIGRATION_USERNAME`, `ORDER_MIGRATION_PASSWORD`, `ORDER_INTERNAL_SECRET`, `RABBITMQ_USERNAME`, and `RABBITMQ_PASSWORD`. Do not commit credentials. Adjust `configmap.yaml` for the actual PostgreSQL/RabbitMQ service DNS names and JWT issuer used by Auth.

The Order Service is ClusterIP-only. Its current application exposes internal tenant-provisioning endpoints rather than a public order API, so this base intentionally creates no Ingress. Application traffic uses port 8083; health and Prometheus metrics use the internal-only ClusterIP management port 9090.

The workflow publishes images but does not deploy to Kubernetes because no cluster target or deployment credentials are configured. After publishing, update the Kustomize image reference to the desired immutable SHA tag and apply the manifests through your cluster release process.
