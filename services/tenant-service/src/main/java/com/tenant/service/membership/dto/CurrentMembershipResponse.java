package com.tenant.service.membership.dto;

import com.tenant.service.membership.entity.MembershipRole;
import com.tenant.service.membership.entity.MembershipStatus;
import com.tenant.service.security.TenantPermission;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;

public record CurrentMembershipResponse(
        UUID id,
        UUID tenantId,
        UUID userId,
        MembershipRole role,
        MembershipStatus status,
        boolean owner,
        Set<TenantPermission> permissions,
        Instant joinedAt,
        Instant createdAt
) {}
