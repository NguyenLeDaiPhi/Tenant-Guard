package com.orderservice.tenancy.provisioning;

import com.orderservice.platform.entity.ProvisioningStatus;

import java.util.UUID;

/**
 * Immutable result returned by {@link TenantProvisioningService}.
 *
 * @param tenantId            the tenant that was provisioned
 * @param provisioningStatus  the final provisioning state
 * @param schemaName          the derived schema name (never null on success)
 * @param schemaVersion       the highest Flyway migration version applied; {@code null}
 *                            if no migrations were run (e.g. already READY, idempotent return)
 * @param errorCode           machine-readable error code; {@code null} when successful
 * @param message             human-readable outcome message; never contains stack traces
 *                            or SQL details
 */
public record ProvisioningResult(
        UUID tenantId,
        ProvisioningStatus provisioningStatus,
        String schemaName,
        String schemaVersion,
        String errorCode,
        String message
) {}
