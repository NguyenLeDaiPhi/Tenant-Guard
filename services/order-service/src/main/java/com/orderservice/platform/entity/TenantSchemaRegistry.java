package com.orderservice.platform.entity;

import jakarta.persistence.*;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import lombok.ToString;

import java.time.OffsetDateTime;
import java.util.UUID;

/**
 * JPA entity for {@code order_service.tenant_schema_registry}.
 *
 * <p>This table is the Order Service's control-plane record for per-tenant schema
 * provisioning state. It is owned by the {@code order_service_migrator} role and
 * read/written by the {@code order_service} runtime role via JPA.
 *
 * <p>Schema derivation rule (from ADR-003):
 * {@code schema_name = "tenant_" + tenantId.toString().replace("-", "")}
 * e.g. UUID {@code 3aa5f9a5-4b6e-49d8-bcc7-273ab209d951}
 *      → {@code tenant_3aa5f9a54b6e49d8bcc7273ab209d951}
 *
 * <p>The runtime role must NOT use this entity to infer tenant authorization.
 * Authorization is always confirmed with Tenant Service first (ADR-003 §Detailed Workflow).
 */
@Entity
@Table(
        name   = "tenant_schema_registry",
        schema = "order_service",
        uniqueConstraints = {
                @UniqueConstraint(name = "tenant_schema_registry_schema_name_key",
                                  columnNames = "schema_name")
        }
)
@Getter
@Setter
@Builder
@NoArgsConstructor
@AllArgsConstructor
@ToString(exclude = {"errorMessage"})
public class TenantSchemaRegistry {

    /**
     * Immutable tenant UUID — matches the tenant ID issued by the Tenant Service.
     * Never generated inside the Order Service.
     */
    @Id
    @Column(name = "tenant_id", nullable = false, updatable = false)
    private UUID tenantId;

    /**
     * Deterministic schema name: {@code tenant_<32 lowercase hex>}.
     * Validated by the DB CHECK constraint; never set from client input.
     */
    @Column(name = "schema_name", nullable = false, length = 100)
    private String schemaName;

    /**
     * Current lifecycle state of this tenant's Order schema.
     * Stored as a VARCHAR matching the DB CHECK constraint values.
     */
    @Enumerated(EnumType.STRING)
    @Column(name = "provisioning_status", nullable = false, length = 30)
    private ProvisioningStatus provisioningStatus;

    /**
     * Flyway schema version last applied to this tenant's schema.
     * {@code null} until at least one migration has been applied successfully.
     */
    @Column(name = "schema_version", length = 50)
    private String schemaVersion;

    /**
     * Idempotency key / correlation ID supplied by the provisioning request caller.
     * Used to deduplicate concurrent provisioning attempts.
     */
    @Column(name = "provisioning_request_id", length = 255)
    private String provisioningRequestId;

    /**
     * Machine-readable error code when {@code provisioningStatus = FAILED}.
     */
    @Column(name = "error_code", length = 100)
    private String errorCode;

    /**
     * Human-readable error detail when {@code provisioningStatus = FAILED}.
     * Not included in {@code toString()} to avoid leaking stack traces in logs.
     */
    @Column(name = "error_message", length = 1000)
    private String errorMessage;

    /** Row creation timestamp — set once at INSERT, never updated. */
    @Column(name = "created_at", nullable = false, updatable = false,
            columnDefinition = "TIMESTAMPTZ")
    private OffsetDateTime createdAt;

    /** Last modification timestamp — updated on every state change. */
    @Column(name = "updated_at", nullable = false,
            columnDefinition = "TIMESTAMPTZ")
    private OffsetDateTime updatedAt;

    /** Timestamp when active provisioning started. */
    @Column(name = "started_at", columnDefinition = "TIMESTAMPTZ")
    private OffsetDateTime startedAt;

    /** Timestamp when provisioning reached READY. */
    @Column(name = "completed_at", columnDefinition = "TIMESTAMPTZ")
    private OffsetDateTime completedAt;

    /** Last RabbitMQ event ID processed for this tenant provisioning record. */
    @Column(name = "last_event_id")
    private UUID lastEventId;
}
