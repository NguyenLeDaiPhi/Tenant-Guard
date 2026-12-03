package com.orderservice.tenancy.authorization;

import java.util.UUID;

/**
 * Authorization contract between Order Service and Tenant Service.
 * <p>
 * Evaluates whether an authenticated global user (identified by sub UUID)
 * is an active member with appropriate role in the requested tenant.
 */
public interface TenantAuthorizationClient {
    TenantAccessDecision evaluateAccess(UUID tenantId, UUID userId);
}
