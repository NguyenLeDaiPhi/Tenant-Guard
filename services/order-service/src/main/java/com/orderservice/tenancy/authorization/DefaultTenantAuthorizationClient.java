package com.orderservice.tenancy.authorization;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.UUID;

/**
 * Default implementation of {@link TenantAuthorizationClient}.
 * Fails closed unless an authorized membership is proven.
 */
@Component
public class DefaultTenantAuthorizationClient implements TenantAuthorizationClient {

    private static final Logger log = LoggerFactory.getLogger(DefaultTenantAuthorizationClient.class);

    @Override
    public TenantAccessDecision evaluateAccess(UUID tenantId, UUID userId) {
        log.warn("DefaultTenantAuthorizationClient: no remote Tenant Service client configured. Failing closed for tenant {} user {}", tenantId, userId);
        return TenantAccessDecision.denied("Tenant authorization check failed (fail closed)");
    }
}
