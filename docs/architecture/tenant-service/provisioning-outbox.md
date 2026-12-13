# Tenant Provisioning Transactional Outbox Architecture

## 1. Overview and Database Ownership

Tenant Service owns tenant metadata, memberships, subscriptions, entitlement snapshots, provisioning state (`tenant_service.tenant_provisioning`), and the transactional outbox (`tenant_service.outbox_events`) inside the `tenant_service` PostgreSQL schema.

The **Relay Worker** is a background component within the Tenant Service runtime that shares ownership of the `tenant_service` schema. **Order Service** owns its own database/schemas (`order_service` and per-tenant `tenant_<hex>` schemas) and consumes provisioning events asynchronously from RabbitMQ. Tenant Service never performs direct SQL against Order Service or synchronous HTTP provisioning calls inside the tenant creation transaction.

## 2. Transactional Outbox Pattern

### Tenant Creation Transaction Flow

1. A client sends `POST /api/v1/tenants` with a valid Auth JWT.
2. `TenantApplicationService.create` starts a single PostgreSQL `@Transactional` boundary.
3. Within that transaction, Tenant Service persists:
   - `tenant_service.tenants` (`ACTIVE`)
   - `tenant_service.tenant_memberships` (`OWNER`, `ACTIVE`)
   - `tenant_service.tenant_subscriptions` (`ACTIVE` for zero-price/free plans, `PENDING_PAYMENT` for paid/unpriced plans)
   - `tenant_service.subscription_entitlements` (immutable entitlement snapshots)
   - **Provisioning eligibility rule:** If `subscription.status == ACTIVE`, Tenant Service also persists:
     - `tenant_service.tenant_provisioning` (`PENDING`)
     - `tenant_service.outbox_events` (`PENDING`, `TenantProvisioningRequested`, `event_version = 1`)
4. If any insert (including the outbox insert) fails, the entire PostgreSQL transaction rolls back atomically.
5. Tenants created with `PENDING_PAYMENT` do not emit a provisioning outbox event until payment confirmation activates the subscription.

```mermaid
sequenceDiagram
    autonumber
    actor Client
    participant TS as Tenant Service API
    participant DB as Tenant PostgreSQL (tenant_service)
    participant Relay as Relay Worker
    participant RMQ as RabbitMQ (tenantguard.provisioning)

    Client->>TS: POST /api/v1/tenants (Bearer JWT)
    TS->>DB: BEGIN TRANSACTION
    TS->>DB: INSERT tenant, OWNER membership, subscription, entitlements
    TS->>DB: INSERT tenant_provisioning (PENDING)
    TS->>DB: INSERT outbox_events (PENDING, TenantProvisioningRequested)
    TS->>DB: COMMIT
    TS-->>Client: 201 Created

    loop Periodic Poll
        Relay->>DB: BEGIN Tx A: SELECT ... FOR UPDATE SKIP LOCKED
        Relay->>DB: UPDATE status=PROCESSING, lock_owner, lock_expires_at
        Relay->>DB: COMMIT Tx A
        Relay->>RMQ: Publish message (persistent) + wait publisher confirm
        RMQ-->>Relay: Basic.Ack (confirmed)
        Relay->>DB: BEGIN Tx B: UPDATE status=PUBLISHED, published_at
        Relay->>DB: COMMIT Tx B
    TR->>TDB: Tx B: Mark PUBLISHED (lock_owner + lock_version fenced)
    end
```

For the full downstream Order Service consumption and result feedback loop (`order.events` -> `tenant.provisioning-result.queue`), see [Order Service Provisioning Consumer](../order-service/provisioning-consumer.md).

## 3. RabbitMQ Topology

| Component           | Name                                                                                                  | Properties                                                        |
| ------------------- | ----------------------------------------------------------------------------------------------------- | ----------------------------------------------------------------- |
| Request Exchange    | `tenantguard.provisioning`                                                                          | Topic, Durable                                                    |
| Request Queue       | `order.tenant-provisioning`                                                                         | Durable                                                           |
| Request Routing Key | `tenant.provisioning.requested`                                                                     | Bound to `order.tenant-provisioning`                            |
| Result Exchange     | `order.events`                                                                                      | Topic, Durable                                                    |
| Result Queue        | `tenant.provisioning-result.queue`                                                                  | Durable (DLX: `order.events.dlx`)                               |
| Result Routing Keys | `order.provisioning.completed`, `order.provisioning.failed`                                       | Bound to `tenant.provisioning-result.queue`                     |
| Result DLQ          | `tenant.provisioning-result.dlq`                                                                    | Bound to `order.events.dlx` (`order.provisioning.result.dlq`) |
| Delivery Mode       | Persistent (`MessageDeliveryMode.PERSISTENT`)                                                       | Survives broker restarts                                          |
| Confirmations       | `spring.rabbitmq.publisher-confirm-type=correlated`, `publisher-returns=true`, `mandatory=true` | Unroutable or nacked messages trigger retry                       |
| Listener Ack Mode   | `AcknowledgeMode.MANUAL` (`default-requeue-rejected=false`)                                       | ACK only after DB commit; invalid/mismatched events dead-lettered |

## 4. Event Contract (`TenantProvisioningRequested`)

```json
{
  "eventId": "uuid",
  "eventType": "TenantProvisioningRequested",
  "eventVersion": 1,
  "occurredAt": "2026-11-27T08:30:00Z",
  "payload": {
    "tenantId": "uuid",
    "provisioningRequestId": "uuid"
  }
}
```

- Minimal payload: no passwords, secrets, personal data, or client-supplied schema names.
- Order Service derives its PostgreSQL schema name deterministically from `payload.tenantId` (`tenant_<32-hex>`).

## 5. Event State Transitions, Retry, and Lease Recovery

```mermaid
stateDiagram-v2
    [*] --> PENDING: Inserted in tenant creation Tx
    PENDING --> PROCESSING: Claimed (FOR UPDATE SKIP LOCKED)
    PROCESSING --> PUBLISHED: RabbitMQ Ack & not returned
    PROCESSING --> PENDING: Publish failed / returned (attempt < maxAttempts, backoff applied)
    PROCESSING --> PENDING: Lease expired (reclaimed by worker)
    PROCESSING --> FAILED: attemptCount >= maxAttempts
    PUBLISHED --> [*]
    FAILED --> [*]
```

- **Short Transactions:** The Relay Worker never holds a PostgreSQL transaction open while waiting on RabbitMQ. Claiming (`Tx A`) and status finalization (`Tx B`) are separate short transactions.
- **Concurrency:** `FOR UPDATE SKIP LOCKED` allows multiple Relay Worker instances to poll concurrently without claiming the same unexpired event.
- **Lease Recovery:** If a worker crashes while holding a `PROCESSING` lease, another worker reclaims the row once `lock_expires_at <= now`.
- **Exponential Backoff:** Failed publications transition back to `PENDING` with `next_retry_at = now + min(initialBackoff * 2^(attempt - 1), maxBackoff)` until `maxAttempts` is reached, at which point the event moves to `FAILED` for operator inspection.

## 6. At-Least-Once Delivery and Consumer Idempotency

Because a worker may crash *after* RabbitMQ confirms a message but *before* `Tx B` marks the outbox row `PUBLISHED`, expired lease recovery can republish the same event.

Therefore, this architecture provides **at-least-once delivery** (not exactly-once). Downstream consumers in Order Service **must** be idempotent using `tenantId` / `provisioningRequestId` and advisory locks.

## 7. Observability

Micrometer metrics exposed via Actuator:

- `tenant.outbox.pending.count` (gauge)
- `tenant.outbox.events.claimed` (counter)
- `tenant.outbox.events.published` (counter)
- `tenant.outbox.events.failed` (counter)
- `tenant.outbox.events.retried` (counter)
- `tenant.outbox.leases.expired` (counter)
- `tenant.outbox.events.permanently_failed` (counter)
- `tenant.outbox.publish.latency` (timer)

## 8. Local Development & Troubleshooting

1. Ensure `.env` includes `RABBITMQ_USERNAME` and `RABBITMQ_PASSWORD`.
2. Start PostgreSQL, RabbitMQ, and Tenant Service:
   ```powershell
   docker compose up -d postgres tenant-schema-bootstrap rabbitmq tenant-service
   ```
3. Run the full test suite (PostgreSQL + RabbitMQ Testcontainers):
   ```powershell
   .\services\tenant-service\mvnw.cmd --batch-mode -f services\tenant-service\pom.xml clean verify
   ```
4. **Troubleshooting `FAILED` events:** Inspect `last_error` in `tenant_service.outbox_events WHERE status = 'FAILED'`. After resolving broker/topology issues, reset `status = 'PENDING'`, `attempt_count = 0`, `next_retry_at = NOW()` to replay safely.
