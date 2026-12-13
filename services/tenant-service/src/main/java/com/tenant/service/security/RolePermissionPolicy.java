package com.tenant.service.security;

import com.tenant.service.membership.entity.MembershipRole;

import java.util.EnumMap;
import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

/**
 * Centralized role-to-permission policy owned by Tenant Service.
 * Business services (such as Order Service) must never duplicate this policy.
 */
public final class RolePermissionPolicy {
    private static final Map<MembershipRole, Set<TenantPermission>> ROLE_PERMISSIONS;

    static {
        EnumMap<MembershipRole, Set<TenantPermission>> map = new EnumMap<>(MembershipRole.class);

        map.put(MembershipRole.OWNER, EnumSet.allOf(TenantPermission.class));

        map.put(MembershipRole.ADMIN, EnumSet.of(
                TenantPermission.TENANT_READ,
                TenantPermission.MEMBER_READ,
                TenantPermission.MEMBER_INVITE,
                TenantPermission.MEMBER_MANAGE,
                TenantPermission.PRODUCT_READ,
                TenantPermission.PRODUCT_CREATE,
                TenantPermission.PRODUCT_UPDATE,
                TenantPermission.PRODUCT_DEACTIVATE,
                TenantPermission.ORDER_READ,
                TenantPermission.ORDER_CREATE,
                TenantPermission.ORDER_UPDATE,
                TenantPermission.ORDER_CANCEL));

        map.put(MembershipRole.MANAGER, EnumSet.of(
                TenantPermission.TENANT_READ,
                TenantPermission.MEMBER_READ,
                TenantPermission.PRODUCT_READ,
                TenantPermission.PRODUCT_CREATE,
                TenantPermission.PRODUCT_UPDATE,
                TenantPermission.PRODUCT_DEACTIVATE,
                TenantPermission.ORDER_READ,
                TenantPermission.ORDER_CREATE,
                TenantPermission.ORDER_UPDATE,
                TenantPermission.ORDER_CANCEL));

        map.put(MembershipRole.MEMBER, EnumSet.of(
                TenantPermission.TENANT_READ,
                TenantPermission.PRODUCT_READ,
                TenantPermission.ORDER_READ,
                TenantPermission.ORDER_CREATE,
                TenantPermission.ORDER_UPDATE));

        map.put(MembershipRole.VIEWER, EnumSet.of(
                TenantPermission.TENANT_READ,
                TenantPermission.PRODUCT_READ,
                TenantPermission.ORDER_READ));

        ROLE_PERMISSIONS = Map.copyOf(map);
    }

    private RolePermissionPolicy() {
    }

    public static Set<TenantPermission> permissionsFor(MembershipRole role) {
        if (role == null) {
            return Set.of();
        }
        return ROLE_PERMISSIONS.getOrDefault(role, Set.of());
    }

    public static boolean hasPermission(MembershipRole role, TenantPermission permission) {
        if (role == null || permission == null) {
            return false;
        }
        return permissionsFor(role).contains(permission);
    }
}
