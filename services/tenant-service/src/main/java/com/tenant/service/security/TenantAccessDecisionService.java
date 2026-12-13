package com.tenant.service.security;

import com.tenant.service.membership.entity.MembershipStatus;
import com.tenant.service.membership.entity.TenantMembership;
import com.tenant.service.membership.repository.TenantMembershipRepository;
import com.tenant.service.provisioning.entity.ProvisioningStatus;
import com.tenant.service.provisioning.entity.TenantProvisioning;
import com.tenant.service.provisioning.repository.TenantProvisioningRepository;
import com.tenant.service.subscription.entity.EntitlementType;
import com.tenant.service.subscription.entity.SubscriptionEntitlement;
import com.tenant.service.subscription.entity.TenantSubscription;
import com.tenant.service.subscription.entity.TenantSubscriptionStatus;
import com.tenant.service.subscription.repository.SubscriptionEntitlementRepository;
import com.tenant.service.subscription.repository.TenantSubscriptionRepository;
import com.tenant.service.tenant.entity.Tenant;
import com.tenant.service.tenant.entity.TenantStatus;
import com.tenant.service.tenant.repository.TenantRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.Optional;
import java.util.Set;
import java.util.UUID;

@Service
public class TenantAccessDecisionService {

    private static final Logger log = LoggerFactory.getLogger(TenantAccessDecisionService.class);

    private final TenantRepository tenantRepository;
    private final TenantMembershipRepository membershipRepository;
    private final TenantSubscriptionRepository subscriptionRepository;
    private final SubscriptionEntitlementRepository subscriptionEntitlementRepository;
    private final TenantProvisioningRepository tenantProvisioningRepository;

    public TenantAccessDecisionService(
            TenantRepository tenantRepository,
            TenantMembershipRepository membershipRepository,
            TenantSubscriptionRepository subscriptionRepository,
            SubscriptionEntitlementRepository subscriptionEntitlementRepository,
            TenantProvisioningRepository tenantProvisioningRepository) {
        this.tenantRepository = tenantRepository;
        this.membershipRepository = membershipRepository;
        this.subscriptionRepository = subscriptionRepository;
        this.subscriptionEntitlementRepository = subscriptionEntitlementRepository;
        this.tenantProvisioningRepository = tenantProvisioningRepository;
    }

    @Transactional(readOnly = true)
    public TenantAccessDecisionResponse evaluate(
            UUID tenantId,
            UUID userId,
            TenantAccessCheckRequest request) {

        if (tenantId == null || userId == null || request == null || request.permission() == null) {
            throw new IllegalArgumentException("tenantId, userId, and permission are required.");
        }

        // 1. Tenant existence and status
        Optional<Tenant> tenantOpt = tenantRepository.findById(tenantId);
        if (tenantOpt.isEmpty()) {
            log.debug("Access denied [TENANT_NOT_FOUND]: tenantId={}, userId={}, permission={}",
                    tenantId, userId, request.permission());
            return TenantAccessDecisionResponse.denied(
                    tenantId, userId, null, null,
                    AccessDecisionReason.TENANT_NOT_FOUND, "Tenant was not found.");
        }

        Tenant tenant = tenantOpt.get();
        ProvisioningStatus provisioningStatus = tenantProvisioningRepository.findByTenantId(tenantId)
                .map(TenantProvisioning::getStatus)
                .orElse(null);

        if (tenant.getStatus() == TenantStatus.SUSPENDED) {
            log.debug("Access denied [TENANT_SUSPENDED]: tenantId={}, userId={}", tenantId, userId);
            return TenantAccessDecisionResponse.denied(
                    tenantId, userId, null, provisioningStatus,
                    AccessDecisionReason.TENANT_SUSPENDED, "Tenant is suspended.");
        }
        if (tenant.getStatus() == TenantStatus.DEACTIVATED) {
            log.debug("Access denied [TENANT_DEACTIVATED]: tenantId={}, userId={}", tenantId, userId);
            return TenantAccessDecisionResponse.denied(
                    tenantId, userId, null, provisioningStatus,
                    AccessDecisionReason.TENANT_DEACTIVATED, "Tenant is deactivated.");
        }

        // 2. Active user membership
        Optional<TenantMembership> membershipOpt = membershipRepository.findByTenantIdAndUserId(tenantId, userId);
        if (membershipOpt.isEmpty()) {
            log.debug("Access denied [MEMBERSHIP_NOT_FOUND]: tenantId={}, userId={}", tenantId, userId);
            return TenantAccessDecisionResponse.denied(
                    tenantId, userId, null, provisioningStatus,
                    AccessDecisionReason.MEMBERSHIP_NOT_FOUND, "User is not a member of the requested tenant.");
        }

        TenantMembership membership = membershipOpt.get();
        if (membership.getStatus() != MembershipStatus.ACTIVE) {
            log.debug("Access denied [MEMBERSHIP_INACTIVE]: tenantId={}, userId={}, membershipStatus={}",
                    tenantId, userId, membership.getStatus());
            return TenantAccessDecisionResponse.denied(
                    tenantId, userId, membership.getRole(), provisioningStatus,
                    AccessDecisionReason.MEMBERSHIP_INACTIVE, "User membership is not active.");
        }

        // 3. Role permissions
        Set<TenantPermission> permissions = RolePermissionPolicy.permissionsFor(membership.getRole());
        if (!permissions.contains(request.permission())) {
            log.debug("Access denied [INSUFFICIENT_PERMISSION]: tenantId={}, userId={}, role={}, required={}",
                    tenantId, userId, membership.getRole(), request.permission());
            return TenantAccessDecisionResponse.denied(
                    tenantId, userId, membership.getRole(), provisioningStatus,
                    AccessDecisionReason.INSUFFICIENT_PERMISSION,
                    "Role " + membership.getRole() + " lacks permission " + request.permission() + ".");
        }

        // 4. Subscription entitlements where applicable
        if (request.requiredEntitlement() != null && !request.requiredEntitlement().isBlank()) {
            String entitlementKey = request.requiredEntitlement().trim();
            if (!hasActiveEntitlement(tenantId, entitlementKey)) {
                log.debug("Access denied [FEATURE_NOT_ENTITLED]: tenantId={}, userId={}, entitlement={}",
                        tenantId, userId, entitlementKey);
                return TenantAccessDecisionResponse.denied(
                        tenantId, userId, membership.getRole(), provisioningStatus,
                        AccessDecisionReason.FEATURE_NOT_ENTITLED,
                        "Subscription does not entitle feature '" + entitlementKey + "'.");
            }
        }

        // 5. Provisioning readiness where business operations require it
        if (request.effectiveRequireReady() && provisioningStatus != ProvisioningStatus.READY) {
            log.debug("Access denied [TENANT_NOT_READY]: tenantId={}, userId={}, provisioningStatus={}",
                    tenantId, userId, provisioningStatus);
            return TenantAccessDecisionResponse.denied(
                    tenantId, userId, membership.getRole(), provisioningStatus,
                    AccessDecisionReason.TENANT_NOT_READY,
                    "Tenant provisioning is not READY (current status: " + provisioningStatus + ").");
        }

        return TenantAccessDecisionResponse.allowed(
                tenantId, userId, membership.getRole(), permissions, provisioningStatus);
    }

    private boolean hasActiveEntitlement(UUID tenantId, String entitlementKey) {
        Optional<TenantSubscription> subscriptionOpt = subscriptionRepository.findByTenantId(tenantId);
        if (subscriptionOpt.isEmpty() || subscriptionOpt.get().getStatus() != TenantSubscriptionStatus.ACTIVE) {
            return false;
        }
        Optional<SubscriptionEntitlement> entitlementOpt = subscriptionEntitlementRepository
                .findBySubscriptionIdAndEntitlementKey(subscriptionOpt.get().getId(), entitlementKey);
        if (entitlementOpt.isEmpty()) {
            return false;
        }
        SubscriptionEntitlement entitlement = entitlementOpt.get();
        if (entitlement.getValueType() == EntitlementType.BOOLEAN) {
            return Boolean.TRUE.equals(entitlement.getBooleanValue());
        }
        if (entitlement.getValueType() == EntitlementType.INTEGER) {
            return entitlement.getIntegerValue() != null && entitlement.getIntegerValue() > 0;
        }
        return entitlement.getStringValue() != null && !entitlement.getStringValue().isBlank();
    }
}
