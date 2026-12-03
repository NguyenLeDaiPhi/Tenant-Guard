package com.orderservice.tenancy.authorization;

public record TenantAccessDecision(
        boolean authorized,
        String role,
        String failureReason
) {
    public static TenantAccessDecision allowed(String role) {
        return new TenantAccessDecision(true, role, null);
    }

    public static TenantAccessDecision denied(String reason) {
        return new TenantAccessDecision(false, null, reason);
    }
}
