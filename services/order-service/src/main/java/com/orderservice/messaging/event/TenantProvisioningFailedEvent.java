package com.orderservice.messaging.event;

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
    public static final int CURRENT_VERSION = 1;
    public static final String STATUS_FAILED = "FAILED";

    public static TenantProvisioningFailedEvent of(
            UUID eventId,
            UUID tenantId,
            UUID provisioningRequestId,
            String failureCode,
            String failureMessage,
            Instant occurredAt) {
        return new TenantProvisioningFailedEvent(
                eventId,
                EVENT_TYPE,
                CURRENT_VERSION,
                occurredAt,
                new Payload(tenantId, provisioningRequestId, STATUS_FAILED, failureCode, failureMessage));
    }

    public record Payload(
            UUID tenantId,
            UUID provisioningRequestId,
            String status,
            String failureCode,
            String failureMessage
    ) {}
}
