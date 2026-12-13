package com.tenant.service.security;

import com.tenant.service.membership.entity.MembershipRole;
import com.tenant.service.provisioning.entity.ProvisioningStatus;

import java.util.Set;
import java.util.UUID;

public record TenantAccessDecisionResponse(
        boolean authorized,
        UUID tenantId,
        UUID userId,
        MembershipRole role,
        Set<TenantPermission> permissions,
        ProvisioningStatus provisioningStatus,
        AccessDecisionReason decisionReason,
        String message
) {
    public static TenantAccessDecisionResponse allowed(
            UUID tenantId,
            UUID userId,
            MembershipRole role,
            Set<TenantPermission> permissions,
            ProvisioningStatus provisioningStatus) {
        return new TenantAccessDecisionResponse(
                true,
                tenantId,
                userId,
                role,
                permissions,
                provisioningStatus,
                AccessDecisionReason.AUTHORIZED,
                "Access authorized.");
    }

    public static TenantAccessDecisionResponse denied(
            UUID tenantId,
            UUID userId,
            MembershipRole role,
            ProvisioningStatus provisioningStatus,
            AccessDecisionReason reason,
            String message) {
        return new TenantAccessDecisionResponse(
                false,
                tenantId,
                userId,
                role,
                Set.of(),
                provisioningStatus,
                reason,
                message);
    }
}
