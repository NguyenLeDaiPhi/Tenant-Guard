package com.orderservice.messaging.event;

import java.time.Instant;
import java.util.UUID;

public record TenantProvisioningCompletedEvent(
        UUID eventId,
        String eventType,
        int eventVersion,
        Instant occurredAt,
        Payload payload
) {
    public static final String EVENT_TYPE = "TenantProvisioningCompleted";
    public static final int CURRENT_VERSION = 1;
    public static final String STATUS_READY = "READY";

    public static TenantProvisioningCompletedEvent of(
            UUID eventId,
            UUID tenantId,
            UUID provisioningRequestId,
            Instant occurredAt) {
        return new TenantProvisioningCompletedEvent(
                eventId,
                EVENT_TYPE,
                CURRENT_VERSION,
                occurredAt,
                new Payload(tenantId, provisioningRequestId, STATUS_READY));
    }

    public record Payload(
            UUID tenantId,
            UUID provisioningRequestId,
            String status
    ) {}
}
