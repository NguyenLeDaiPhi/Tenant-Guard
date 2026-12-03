package com.orderservice.shared;

import com.fasterxml.jackson.annotation.JsonInclude;

import java.time.Instant;
import java.util.UUID;

@JsonInclude(JsonInclude.Include.NON_NULL)
public record ApiError(
        UUID tenantId,
        String provisioningStatus,
        String errorCode,
        String message,
        Instant timestamp
) {
    public static ApiError of(String errorCode, String message) {
        return new ApiError(null, null, errorCode, message, Instant.now());
    }

    public static ApiError of(UUID tenantId, String provisioningStatus, String errorCode, String message) {
        return new ApiError(tenantId, provisioningStatus, errorCode, message, Instant.now());
    }
}
