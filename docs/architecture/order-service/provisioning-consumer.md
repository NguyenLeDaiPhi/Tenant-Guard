# Order Service Asynchronous Tenant Provisioning & Result Outbox

## 1. Overview and Database Ownership

Order Service owns all order business data (`tenant_<32-hex>` schemas) and its control-plane metadata in the `order_service` PostgreSQL schema:

- `order_service.tenant_schema_registry`: per-tenant schema provisioning state machine (`PENDING`, `PROVISIONING`, `READY`, `FAILED`), derived schema name, applied Flyway version, timestamps (`started_at`, `completed_at`), and failure diagnostics.
- `order_service.processed_events`: durable idempotency ledger keyed by `event_id` (`UUID`) for consumed RabbitMQ events.
- `order_service.outbox_events`: Transactional Outbox for provisioning result events (`TenantProvisioningCompleted`, `TenantProvisioningFailed`) with `lock_version` fencing against stale relay workers.
- `tenant_<32-hex>` schemas: isolated tenant tables (`orders`, `order_items`) and independent per-tenant `flyway_schema_history`.

Order Service never queries `tenant_service` or `auth_service` database schemas, never uses cross-service foreign keys, and never accepts schema names from external event payloads.

## 2. End-to-End Provisioning Sequence

```mermaid
sequenceDiagram
    autonumber
    participant TS as Tenant Service
    participant TDB as Tenant DB (tenant_service)
    participant TR as Tenant Outbox Relay
    participant MQ as RabbitMQ
    participant OS as Order Service Consumer
    participant ODB as Order DB (order_service + tenant_<hex>)
    participant OR as Order Outbox Relay
    participant TSR as Tenant Result Listener

    TS->>TDB: Tx: Create tenant + provisioning (PENDING) + outbox (TenantProvisioningRequested)
    TDB-->>TS: Commit

    TR->>TDB: Tx A: Claim PENDING/expired PROCESSING (FOR UPDATE SKIP LOCKED)
    TR->>MQ: Publish TenantProvisioningRequested (tenantguard.provisioning -> order.tenant-provisioning)
    MQ-->>TR: Publisher Confirm + Routing Check
    TR->>TDB: Tx B: Mark PUBLISHED (lock_owner + lock_version fenced)

    MQ->>OS: Deliver TenantProvisioningRequested (Manual ACK)
    OS->>OS: Validate JSON envelope, UUIDs, eventVersion == 1
    OS->>ODB: Short Tx 1: Idempotency check + upsert PROVISIONING (FOR UPDATE)
    ODB-->>OS: Commit Short Tx 1
    OS->>ODB: Session Advisory Lock + CREATE SCHEMA IF NOT EXISTS + Tenant Flyway migrate()
    alt All Tenant Migrations Succeed
        OS->>ODB: Short Tx 2a: Update READY + insert processed_events + insert TenantProvisioningCompleted outbox
        ODB-->>OS: Commit Short Tx 2a
        OS-->>MQ: basicAck(deliveryTag)
    else Migration Failure
        OS->>ODB: Short Tx 2b: Update FAILED + insert processed_events + insert TenantProvisioningFailed outbox
        ODB-->>OS: Commit Short Tx 2b
        OS-->>MQ: basicAck(deliveryTag)
    else Invalid Payload or Exhausted Transient Retries
        OS->>MQ: Publish to DLX (tenantguard.provisioning.dlx -> order.tenant-provisioning.dlq)
        MQ-->>OS: Publisher Confirm
        OS-->>MQ: basicAck(deliveryTag)
    end

    OR->>ODB: Tx A: Claim result outbox event
    OR->>MQ: Publish TenantProvisioningCompleted / Failed (order.events)
    MQ-->>OR: Publisher Confirm + Routing Check
    OR->>ODB: Tx B: Mark PUBLISHED (fenced)

    MQ->>TSR: Deliver result (tenant.provisioning-result.queue, Manual ACK)
    TSR->>TDB: Tx: Check processed_events + lock tenant_provisioning + enforce state machine + save processed_events
    TDB-->>TSR: Commit
    TSR-->>MQ: basicAck(deliveryTag)
```

## 3. RabbitMQ Topology

| Flow                      | Exchange                     | Exchange Type   | Routing Key(s)                                                  | Queue                                          | Dead-Letter Exchange / Queue                                         |
| ------------------------- | ---------------------------- | --------------- | --------------------------------------------------------------- | ---------------------------------------------- | -------------------------------------------------------------------- |
| Request (Tenant -> Order) | `tenantguard.provisioning` | Topic (Durable) | `tenant.provisioning.requested`                               | `order.tenant-provisioning` (Durable)        | `tenantguard.provisioning.dlx` / `order.tenant-provisioning.dlq` |
| Result (Order -> Tenant)  | `order.events`             | Topic (Durable) | `order.provisioning.completed`, `order.provisioning.failed` | `tenant.provisioning-result.queue` (Durable) | `order.events.dlx` / `tenant.provisioning-result.dlq`            |

Note: `order.tenant-provisioning` keeps the exact durable queue declaration matching Tenant Service so already-provisioned brokers never hit `PRECONDITION_FAILED` argument mismatches; invalid and retry-exhausted messages are durably published to `tenantguard.provisioning.dlx` (`order.tenant-provisioning.dlq`) with diagnostic headers before ACK.

## 4. Event Contracts (Version 1)

### `TenantProvisioningRequested` (Consumed)

```json
{
  "eventId": "uuid",
  "eventType": "TenantProvisioningRequested",
  "eventVersion": 1,
  "occurredAt": "2026-12-04T08:00:00Z",
  "payload": {
    "tenantId": "uuid",
    "provisioningRequestId": "uuid"
  }
}
```

### `TenantProvisioningCompleted` (Published via Outbox)

```json
{
  "eventId": "uuid",
  "eventType": "TenantProvisioningCompleted",
  "eventVersion": 1,
  "occurredAt": "2026-12-04T08:05:00Z",
  "payload": {
    "tenantId": "uuid",
    "provisioningRequestId": "uuid",
    "status": "READY"
  }
}
```

### `TenantProvisioningFailed` (Published via Outbox)

```json
{
  "eventId": "uuid",
  "eventType": "TenantProvisioningFailed",
  "eventVersion": 1,
  "occurredAt": "2026-12-04T08:05:00Z",
  "payload": {
    "tenantId": "uuid",
    "provisioningRequestId": "uuid",
    "status": "FAILED",
    "failureCode": "TENANT_SCHEMA_MIGRATION_FAILED",
    "failureMessage": "Tenant schema migration failed."
  }
}
```

## 5. Schema Naming & Flyway Isolation

- Schema names are derived strictly from the parsed `UUID tenantId` in `SchemaNameDeriver`:
  `tenant_<32-lowercase-hex>` validated against `^tenant_[a-f0-9]{32}$`.
- Platform migrations (`classpath:db/migration/platform/`) target `order_service` with `order_service_flyway_schema_history`.
- Tenant migrations (`classpath:db/tenant-migration/`) target each tenant schema independently with `<schema>.flyway_schema_history`.
- Hibernate runs with `ddl-auto: validate` against `order_service` only and never creates or alters tenant schemas.

## 6. Provisioning State Machine & Transaction Boundaries

```mermaid
stateDiagram-v2
    [*] --> PENDING: Upserted in Short Tx 1
    PENDING --> PROVISIONING: Short Tx 1 (row locked FOR UPDATE)
    PROVISIONING --> READY: Flyway verified + Short Tx 2a (+ Outbox)
    PROVISIONING --> FAILED: Migration error + Short Tx 2b (+ Outbox)
    PROVISIONING --> PROVISIONING: Lease expired (crash recovery)
    FAILED --> PROVISIONING: Controlled retry
    READY --> READY: Idempotent return (never regresses to FAILED)
```

### Transaction & Recovery Boundaries

| Phase                                                                  | Transactional?                                                              | Locking / Safety Mechanism                                                        | Crash / Failure Behavior                                                                                                                                     |
| ---------------------------------------------------------------------- | --------------------------------------------------------------------------- | --------------------------------------------------------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------ |
| **Short Tx 1 (`beginProvisioning`)**                           | Yes (`REQUIRES_NEW`)                                                      | `INSERT ... ON CONFLICT DO NOTHING` + `SELECT ... FOR UPDATE`                 | Persists `PROVISIONING` with `started_at` & `updated_at` before DDL starts                                                                             |
| **DDL & Flyway Execution**                                       | No (dedicated `migrationConnection`)                                      | PostgreSQL session advisory lock `pg_try_advisory_lock(key)`                    | Crash leaves `PROVISIONING` until `leaseDuration` expires; retry safely re-runs idempotent `CREATE SCHEMA IF NOT EXISTS` and pending Flyway migrations |
| **Short Tx 2a / 2b (`completeSuccess` / `completeFailure`)** | Yes (`REQUIRES_NEW`)                                                      | `SELECT ... FOR UPDATE` + `ProvisioningStateMachine`                          | Atomically updates registry, `processed_events`, and `outbox_events` (`PENDING`)                                                                       |
| **Outbox Relay (`OrderOutboxRelayWorker`)**                    | Short Tx A (claim) + Short Tx B (finalize); **Broker I/O outside Tx** | `FOR UPDATE SKIP LOCKED` + `lock_owner` & `lock_version` conditional update | Stale workers cannot overwrite reclaimed events; publisher confirms + mandatory returns verified before `PUBLISHED`                                        |

## 7. Failure Handling & Recovery

- **Malformed JSON / missing fields / invalid UUID / unsupported `eventVersion`:** Rejected immediately in `ProvisioningEventValidator`, routed to `order.tenant-provisioning.dlq` with `x-dlq-error-code`, then ACKed (no infinite requeue).
- **Concurrent lock (`PROVISIONING_LOCKED`) or transient DB failure:** Consumer retries locally with bounded exponential backoff (`order.provisioning.consumer.max-attempts`, default 3). If exhausted, routes to `order.tenant-provisioning.dlq` instead of looping forever.
- **Tenant Flyway migration failure:** Persisted atomically (`FAILED` + `processed_events` + `TenantProvisioningFailed` outbox event) with sanitized error code/message (no credentials or stack traces), then ACKed. Replaying a fixed migration later transitions `FAILED -> PROVISIONING -> READY`.
- **Stale outbox worker crash:** Lease expiration (`order.outbox.lease-duration`) allows another instance to reclaim and increment `lock_version`. Late completion by the crashed worker updates 0 rows.

## 8. Observability

Metrics registered with Micrometer:

- `order.provisioning.success`, `order.provisioning.failure`, `order.provisioning.duplicate`, `order.provisioning.duration`
- `order.provisioning.consumer.failures`, `order.provisioning.consumer.dlq`
- `order.outbox.pending.count`, `order.outbox.failed.count`, `order.outbox.events.claimed`, `order.outbox.events.published`, `order.outbox.events.failed`, `order.outbox.events.retried`, `order.outbox.leases.expired`, `order.outbox.events.permanently_failed`, `order.outbox.publish.latency`

Structured log context across both services shares `eventId`, `tenantId`, `provisioningRequestId`, `eventType`, and `provisioningStatus`.

## 9. Local Development & Test Execution

### Start full Compose stack

```powershell
docker compose up -d --build
```

Verify RabbitMQ container connection inside Compose uses `RABBITMQ_HOST=rabbitmq` and `RABBITMQ_PORT=5672` (never `localhost`).

### Run Order Service unit & Testcontainers integration suites

```powershell
.\services\order-service\mvnw.cmd --batch-mode -f services\order-service\pom.xml clean verify
```

### Run Tenant Service unit & Testcontainers integration suites

```powershell
.\services\tenant-service\mvnw.cmd --batch-mode -f services\tenant-service\pom.xml clean verify
```
