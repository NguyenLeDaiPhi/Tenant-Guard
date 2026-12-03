package com.orderservice.tenancy.provisioning;

import java.util.UUID;

/**
 * Immutable value object carrying the inputs to a tenant provisioning request.
 *
 * <p>{@code tenantId} is the immutable tenant UUID issued by Tenant Service.
 * {@code provisioningRequestId} is a stable idempotency key supplied by the caller
 * (e.g. the Tenant Service outbox command ID) and used to deduplicate concurrent
 * or retried provisioning attempts.
 *
 * @param tenantId              the tenant to provision; must be a valid UUID
 * @param provisioningRequestId a stable, unique key for this provisioning attempt;
 *                              used for idempotency checks
 */
public record ProvisioningRequest(UUID tenantId, String provisioningRequestId) {}
