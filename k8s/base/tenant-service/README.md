# Tenant Service Kubernetes Base

The production image is selected by
[`k8s/overlays/production/kustomization.yaml`](../../overlays/production/kustomization.yaml).
Deploy the complete stack with `kubectl apply -k k8s/overlays/production`; do
not apply this service base by itself unless its dependencies and namespace
Secrets are already provisioned.

The Deployment references these Secrets in `tenantguard-app`:

- `tenant-service-db-credentials`: `TENANT_DB_USERNAME`, `TENANT_DB_PASSWORD`,
  `TENANT_MIGRATION_USERNAME`, `TENANT_MIGRATION_PASSWORD`.
- `tenant-internal-service-credentials`: `TENANT_INTERNAL_SERVICE_TOKEN`.
  This value must match the value configured for Order Service.
- `tenant-service-rabbitmq-credentials`: `RABBITMQ_USERNAME`,
  `RABBITMQ_PASSWORD`.
- `tenant-service-mail-credentials`: `MAIL_USERNAME` and `MAIL_PASSWORD` for
  the current authenticated SMTP ConfigMap settings.
- `ghcr-auth-service-pull`: GHCR pull credentials if the Tenant package is
  private.

The service needs PostgreSQL at the configured `DATABASE_URL`, RabbitMQ at
`RABBITMQ_HOST:5672`, and Auth Service at `auth-service:8081`. The current
RabbitMQ ConfigMap value `rabbitmq` requires a Service resolvable by that name
from `tenantguard-app`; use the actual fully qualified service DNS if the
broker is in another namespace. This Kubernetes directory does not deploy
PostgreSQL or RabbitMQ.

An NGINX Ingress controller and the `tenantguard-tls` TLS Secret are required
for the Tenant Ingress. The application uses HTTP port 8082 and the internal
management/metrics port 9090. Actuator endpoints are not exposed through the
Ingress. Secrets and external dependencies must be verified before rollout.
