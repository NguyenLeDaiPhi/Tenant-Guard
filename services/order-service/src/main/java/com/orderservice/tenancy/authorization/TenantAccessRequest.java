package com.orderservice.tenancy.authorization;

public record TenantAccessRequest(
        String permission,
        String requiredEntitlement,
        boolean requireReady
) {
    public static TenantAccessRequest of(String permission) {
        return new TenantAccessRequest(permission, null, true);
    }

    public static TenantAccessRequest of(String permission, String requiredEntitlement, boolean requireReady) {
        return new TenantAccessRequest(permission, requiredEntitlement, requireReady);
    }
}
