package com.orderservice.messaging.event;

import java.time.Instant;
import java.util.UUID;

public record TenantProvisioningRequestedEvent(
        UUID eventId,
        String eventType,
        int eventVersion,
        Instant occurredAt,
        Payload payload
) {
    public static final String EVENT_TYPE = "TenantProvisioningRequested";
    public static final int SUPPORTED_VERSION = 1;

    public record Payload(
            UUID tenantId,
            UUID provisioningRequestId
    ) {}
}
