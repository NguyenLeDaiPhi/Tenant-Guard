package com.tenant.service.provisioning.event;

import java.time.Instant;
import java.util.UUID;

/**
 * Versioned outbox event contract emitted when a tenant becomes eligible for
 * asynchronous Order Service schema provisioning.
 */
public record TenantProvisioningRequestedEvent(
        UUID eventId,
        String eventType,
        int eventVersion,
        Instant occurredAt,
        Payload payload
) {
    public static final String EVENT_TYPE = "TenantProvisioningRequested";
    public static final int CURRENT_VERSION = 1;

    public static TenantProvisioningRequestedEvent of(
            UUID eventId,
            UUID tenantId,
            UUID provisioningRequestId,
            Instant occurredAt) {
        return new TenantProvisioningRequestedEvent(
                eventId,
                EVENT_TYPE,
                CURRENT_VERSION,
                occurredAt,
                new Payload(tenantId, provisioningRequestId));
    }

    public record Payload(
            UUID tenantId,
            UUID provisioningRequestId
    ) {}
}
