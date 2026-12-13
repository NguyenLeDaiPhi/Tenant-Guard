package com.tenant.service.security;

import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * Internal access-decision API consumed by downstream services (e.g. Order Service).
 * Protected by both {@link InternalServiceAuthFilter} ({@code X-Service-Token}) and
 * RS256 end-user JWT validation. The user identity is always derived from the verified
 * JWT subject via {@link CurrentUserProvider}.
 */
@RestController
@RequestMapping("/internal/v1/tenants/{tenantId}/access-decisions")
public class InternalTenantAccessController {

    private final TenantAccessDecisionService accessDecisionService;
    private final CurrentUserProvider currentUserProvider;

    public InternalTenantAccessController(
            TenantAccessDecisionService accessDecisionService,
            CurrentUserProvider currentUserProvider) {
        this.accessDecisionService = accessDecisionService;
        this.currentUserProvider = currentUserProvider;
    }

    @PostMapping
    public TenantAccessDecisionResponse evaluateAccess(
            @PathVariable UUID tenantId,
            @Valid @RequestBody TenantAccessCheckRequest request) {
        UUID authenticatedUserId = currentUserProvider.userId();
        return accessDecisionService.evaluate(tenantId, authenticatedUserId, request);
    }
}
