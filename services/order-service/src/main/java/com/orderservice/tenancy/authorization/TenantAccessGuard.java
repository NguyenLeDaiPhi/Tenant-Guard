package com.orderservice.tenancy.authorization;

import com.orderservice.tenancy.context.TenantContext;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * Enforces the tenant authorization boundary before establishing tenant context.
 * <p>
 * In accordance with ADR-002 and ADR-003:
 * 1. Client-supplied tenantId is never proof of authorization.
 * 2. Tenant membership and role must be verified by Tenant Service.
 * 3. TenantContext is populated ONLY after access is allowed.
 * 4. Missing or unauthorized requests fail closed.
 */
@Component
public class TenantAccessGuard {

    private final TenantAuthorizationClient authorizationClient;

    public TenantAccessGuard(TenantAuthorizationClient authorizationClient) {
        this.authorizationClient = authorizationClient;
    }

    public void requireAccess(UUID tenantId, UUID userId) {
        if (tenantId == null) {
            throw new IllegalArgumentException("tenantId is required (fail closed)");
        }
        if (userId == null) {
            throw new AccessDeniedException("Authenticated user ID is required (fail closed)");
        }

        TenantAccessDecision decision = authorizationClient.evaluateAccess(tenantId, userId);
        if (decision == null || !decision.authorized()) {
            String reason = decision != null && decision.failureReason() != null
                    ? decision.failureReason()
                    : "Tenant access denied";
            throw new AccessDeniedException(reason);
        }

        TenantContext.set(tenantId);
    }
}
