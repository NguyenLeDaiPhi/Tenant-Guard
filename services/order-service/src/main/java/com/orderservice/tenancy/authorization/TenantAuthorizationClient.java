package com.orderservice.tenancy.authorization;

import java.util.UUID;

/**
 * Authorization contract between Order Service and Tenant Service.
 * <p>
 * Evaluates whether the authenticated end-user (identified by the validated JWT
 * forwarded to Tenant Service) is authorized for the requested tenant, permission,
 * optional subscription entitlement, and provisioning readiness state.
 */
public interface TenantAuthorizationClient {

    TenantAccessDecision evaluateAccess(UUID tenantId, TenantAccessRequest request, String bearerJwt);
}
