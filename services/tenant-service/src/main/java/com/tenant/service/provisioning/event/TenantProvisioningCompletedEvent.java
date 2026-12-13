package com.tenant.service.provisioning.event;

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
    public static final int SUPPORTED_VERSION = 1;
    public static final String STATUS_READY = "READY";

    public record Payload(
            UUID tenantId,
            UUID provisioningRequestId,
            String status
    ) {}
}
