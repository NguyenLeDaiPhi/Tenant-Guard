package com.tenant.service.security;

import com.tenant.service.common.exception.ResourceNotFoundException;
import com.tenant.service.membership.entity.MembershipRole;
import com.tenant.service.membership.entity.MembershipStatus;
import com.tenant.service.membership.entity.TenantMembership;
import com.tenant.service.membership.repository.TenantMembershipRepository;
import com.tenant.service.tenant.entity.Tenant;
import com.tenant.service.tenant.entity.TenantStatus;
import com.tenant.service.tenant.repository.TenantRepository;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.stereotype.Service;

import java.util.UUID;

@Service
public class TenantAuthorizationService {

    private final TenantMembershipRepository membershipRepository;
    private final TenantRepository tenantRepository;

    public TenantAuthorizationService(
            TenantMembershipRepository membershipRepository,
            TenantRepository tenantRepository) {
        this.membershipRepository = membershipRepository;
        this.tenantRepository = tenantRepository;
    }

    public Tenant requireActiveMember(UUID tenantId, UUID userId) {
        Tenant tenant = requireActiveTenant(tenantId);
        if (!membershipRepository.existsByTenantIdAndUserIdAndStatus(
                tenantId, userId, MembershipStatus.ACTIVE)) {
            throw new ResourceNotFoundException();
        }
        return tenant;
    }

    public Tenant requireActiveTenant(UUID tenantId) {
        return tenantRepository.findById(tenantId)
                .filter(tenant -> tenant.getStatus() == TenantStatus.ACTIVE)
                .orElseThrow(ResourceNotFoundException::new);
    }

    public TenantMembership requireActiveMembership(UUID tenantId, UUID userId) {
        requireActiveTenant(tenantId);
        return membershipRepository.findByTenantIdAndUserIdAndStatus(
                tenantId, userId, MembershipStatus.ACTIVE)
                .orElseThrow(ResourceNotFoundException::new);
    }

    public Tenant requirePermission(UUID tenantId, UUID userId, TenantPermission permission) {
        Tenant tenant = requireActiveTenant(tenantId);
        TenantMembership membership = requireActiveMembership(tenantId, userId);
        if (!RolePermissionPolicy.hasPermission(membership.getRole(), permission)) {
            throw new AccessDeniedException(
                    "Insufficient tenant permission: " + permission + " is required.");
        }
        return tenant;
    }

    public Tenant requireOwner(UUID tenantId, UUID userId) {
        return requirePermission(tenantId, userId, TenantPermission.TENANT_UPDATE);
    }

    public Tenant requireMemberManager(UUID tenantId, UUID userId) {
        return requirePermission(tenantId, userId, TenantPermission.MEMBER_MANAGE);
    }

    public Tenant requireCanInvite(
            UUID tenantId,
            UUID userId,
            MembershipRole invitedRole) {
        Tenant tenant = requirePermission(tenantId, userId, TenantPermission.MEMBER_INVITE);
        MembershipRole requesterRole = membershipRepository.findByTenantIdAndUserIdAndStatus(
                tenantId, userId, MembershipStatus.ACTIVE)
                .map(TenantMembership::getRole)
                .orElseThrow(ResourceNotFoundException::new);
        if (invitedRole == null
                || invitedRole == MembershipRole.OWNER
                || (requesterRole == MembershipRole.ADMIN && invitedRole == MembershipRole.ADMIN)) {
            throw new AccessDeniedException("The caller cannot invite the requested membership role");
        }
        return tenant;
    }
}
