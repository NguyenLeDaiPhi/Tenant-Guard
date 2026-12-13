# Order Service Kubernetes Base

The production image is selected by
[`k8s/overlays/production/kustomization.yaml`](../../overlays/production/kustomization.yaml).
Deploy the complete stack with `kubectl apply -k k8s/overlays/production`; do
not edit the image in this base to select a release.

Create `order-service-credentials` in `tenantguard-app` with
`ORDER_DB_USERNAME`, `ORDER_DB_PASSWORD`, `ORDER_MIGRATION_USERNAME`,
`ORDER_MIGRATION_PASSWORD`, `ORDER_INTERNAL_SECRET`, `RABBITMQ_USERNAME`, and
`RABBITMQ_PASSWORD`. Also provision `tenant-internal-service-credentials`
containing `TENANT_INTERNAL_SERVICE_TOKEN`; its value must match the Tenant
Service's value. Use `ghcr-auth-service-pull` if the Order package is private.
Never commit credential values.

The service needs PostgreSQL at `DATABASE_URL`, RabbitMQ at `RABBITMQ_HOST`,
and the Tenant Service at `TENANT_SERVICE_BASE_URL` (`http://tenant-service:8082`
by default). The short RabbitMQ host `rabbitmq` only resolves when the Service
is reachable by that name from `tenantguard-app`; use its actual fully
qualified DNS name if it is in another namespace. This Kubernetes directory
does not deploy PostgreSQL or RabbitMQ.

Order Service is ClusterIP-only and exposes internal tenant-schema provisioning
APIs, not customer-facing order/product APIs. Application traffic uses port
8083; health and Prometheus metrics use the internal-only management port 9090.
The Deployment retains its non-root/read-only security context, probes, and
resource limits.
