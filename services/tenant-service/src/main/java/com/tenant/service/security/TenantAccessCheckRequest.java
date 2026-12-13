package com.tenant.service.security;

import jakarta.validation.constraints.NotNull;

public record TenantAccessCheckRequest(
        @NotNull(message = "permission is required")
        TenantPermission permission,
        String requiredEntitlement,
        Boolean requireReady
) {
    public boolean effectiveRequireReady() {
        return requireReady == null || requireReady;
    }
}
