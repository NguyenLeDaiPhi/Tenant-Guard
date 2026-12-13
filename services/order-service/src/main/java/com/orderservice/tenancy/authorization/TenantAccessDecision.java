package com.orderservice.tenancy.authorization;

import java.util.Set;
import java.util.UUID;

public record TenantAccessDecision(
        boolean authorized,
        UUID tenantId,
        UUID userId,
        String role,
        Set<String> permissions,
        String provisioningStatus,
        String decisionReason,
        String failureReason
) {
    public static TenantAccessDecision allowed(String role) {
        return new TenantAccessDecision(true, null, null, role, Set.of(), "READY", "AUTHORIZED", null);
    }

    public static TenantAccessDecision allowed(
            UUID tenantId,
            UUID userId,
            String role,
            Set<String> permissions,
            String provisioningStatus) {
        return new TenantAccessDecision(
                true, tenantId, userId, role,
                permissions != null ? Set.copyOf(permissions) : Set.of(),
                provisioningStatus, "AUTHORIZED", null);
    }

    public static TenantAccessDecision denied(String reason) {
        return new TenantAccessDecision(false, null, null, null, Set.of(), null, reason, reason);
    }

    public static TenantAccessDecision denied(String decisionReason, String failureReason) {
        return new TenantAccessDecision(false, null, null, null, Set.of(), null, decisionReason, failureReason);
    }
}
