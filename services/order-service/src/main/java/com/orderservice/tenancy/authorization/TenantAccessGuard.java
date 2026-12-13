package com.orderservice.tenancy.authorization;

import com.orderservice.tenancy.context.TenantContext;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * Enforces the tenant authorization boundary before establishing tenant context.
 * <p>
 * In accordance with ADR-002 and ADR-003:
 * 1. User identity and token come strictly from the validated RS256 JWT in SecurityContext.
 * 2. Client-supplied tenantId is a selector only, never proof of authorization.
 * 3. Tenant membership, role permission, entitlement, and readiness are verified by Tenant Service.
 * 4. TenantContext is populated ONLY after authorization succeeds.
 * 5. Missing, unauthorized, unready, or unavailable dependencies fail closed.
 */
@Component
public class TenantAccessGuard {

    private final TenantAuthorizationClient authorizationClient;

    public TenantAccessGuard(TenantAuthorizationClient authorizationClient) {
        this.authorizationClient = authorizationClient;
    }

    public TenantAccessDecision requireAccess(UUID tenantId, String permission) {
        return requireAccess(tenantId, permission, null, true);
    }

    public TenantAccessDecision requireAccess(
            UUID tenantId,
            String permission,
            String requiredEntitlement,
            boolean requireReady) {
        if (tenantId == null) {
            TenantContext.clear();
            throw new IllegalArgumentException("tenantId is required (fail closed)");
        }
        if (permission == null || permission.isBlank()) {
            TenantContext.clear();
            throw new IllegalArgumentException("permission is required (fail closed)");
        }

        JwtAuthenticationToken jwtAuth = currentJwtAuthentication();
        String bearerJwt = jwtAuth.getToken().getTokenValue();

        TenantAccessDecision decision;
        try {
            decision = authorizationClient.evaluateAccess(
                    tenantId,
                    TenantAccessRequest.of(permission, requiredEntitlement, requireReady),
                    bearerJwt);
        } catch (RuntimeException ex) {
            TenantContext.clear();
            throw new TenantAuthorizationUnavailableException(
                    "Tenant authorization service unavailable (fail closed).");
        }

        if (decision == null || !decision.authorized()) {
            TenantContext.clear();
            throw mapDenial(decision);
        }

        TenantContext.set(tenantId);
        return decision;
    }

    private static JwtAuthenticationToken currentJwtAuthentication() {
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (!(authentication instanceof JwtAuthenticationToken jwtAuth) || !jwtAuth.isAuthenticated()) {
            TenantContext.clear();
            throw new AuthenticationCredentialsNotFoundException("Authenticated JWT is required (fail closed)");
        }
        try {
            UUID.fromString(jwtAuth.getToken().getSubject());
        } catch (RuntimeException ex) {
            TenantContext.clear();
            throw new AuthenticationCredentialsNotFoundException("Authenticated JWT subject must be a valid UUID");
        }
        return jwtAuth;
    }

    private static RuntimeException mapDenial(TenantAccessDecision decision) {
        if (decision == null) {
            return new TenantAuthorizationUnavailableException("Empty tenant authorization decision.");
        }
        String reason = decision.decisionReason();
        if (HttpTenantAuthorizationClient.REASON_DEPENDENCY_UNAVAILABLE.equals(reason)) {
            return new TenantAuthorizationUnavailableException(
                    "Tenant authorization service unavailable (fail closed).");
        }
        if ("TENANT_NOT_READY".equals(reason)) {
            return new TenantNotReadyException(
                    decision.provisioningStatus(),
                    "Tenant provisioning is not ready for business operations.");
        }
        if ("FEATURE_NOT_ENTITLED".equals(reason)) {
            return new AccessDeniedException("Requested operation is not entitled by the tenant subscription.");
        }
        if ("INSUFFICIENT_PERMISSION".equals(reason)) {
            return new AccessDeniedException("Insufficient tenant permission.");
        }
        // Non-disclosing denial for absent/suspended/deactivated tenants or missing/inactive memberships
        return new AccessDeniedException("Tenant access denied.");
    }
}
