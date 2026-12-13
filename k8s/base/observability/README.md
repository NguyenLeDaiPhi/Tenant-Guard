# Shared Kubernetes Observability

This base deploys Prometheus and Grafana in `tenantguard-app` and monitors the Auth, Tenant, and Order Services:

```sh
kubectl apply -k k8s/base/observability
```

Apply the service namespace and service manifests first. The services must publish their Prometheus actuator endpoint on the `management` port (9090). Prometheus uses namespace-scoped Kubernetes endpoint discovery and scrapes only Services named `auth-service`, `tenant-service`, and `order-service` with a port named `management`. Metrics are enabled on a separate management port and are not routed through the application Ingress.

Create the `observability-grafana-credentials` Secret in `tenantguard-app` before applying this base. It must have an `admin-password` key. Use the cluster's secret-management system; do not commit a password in a manifest. Prometheus and Grafana use persistent volume claims (5 GiB and 1 GiB respectively), so the cluster needs a default StorageClass or an explicitly configured storage class.

Access Grafana locally with:

```sh
kubectl -n tenantguard-app port-forward svc/grafana 3000:3000
```

Open `http://localhost:3000` and sign in as `admin` with the provisioned password. The **TenantGuard Services** dashboard shows scrape health, HTTP request rate, p95 request latency, and JVM heap usage for all three services.

Prometheus can be inspected with `kubectl -n tenantguard-app port-forward svc/prometheus 9090:9090`. Both services are ClusterIP-only; no public Ingress is created for monitoring.
