package com.tenant.service.provisioning.event;

import java.time.Instant;
import java.util.UUID;

public record TenantProvisioningFailedEvent(
        UUID eventId,
        String eventType,
        int eventVersion,
        Instant occurredAt,
        Payload payload
) {
    public static final String EVENT_TYPE = "TenantProvisioningFailed";
    public static final int SUPPORTED_VERSION = 1;

    public record Payload(
            UUID tenantId,
            UUID provisioningRequestId,
            String status,
            String failureCode,
            String failureMessage
    ) {}
}
