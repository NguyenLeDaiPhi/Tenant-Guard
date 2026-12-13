package com.tenant.service.security;

import com.tenant.service.membership.entity.MembershipRole;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class RolePermissionPolicyTest {

    @Test
    void roleMatrixEnforcesLeastPrivilegeAcrossAllFiveRoles() {
        // OWNER has every defined permission
        for (TenantPermission permission : TenantPermission.values()) {
            assertThat(RolePermissionPolicy.hasPermission(MembershipRole.OWNER, permission)).isTrue();
        }

        // ADMIN manages members, products, orders, but cannot update tenant metadata
        assertThat(RolePermissionPolicy.hasPermission(MembershipRole.ADMIN, TenantPermission.MEMBER_MANAGE)).isTrue();
        assertThat(RolePermissionPolicy.hasPermission(MembershipRole.ADMIN, TenantPermission.ORDER_CANCEL)).isTrue();
        assertThat(RolePermissionPolicy.hasPermission(MembershipRole.ADMIN, TenantPermission.TENANT_UPDATE)).isFalse();

        // MANAGER operates products and orders, reads members, cannot invite/manage members or update tenant
        assertThat(RolePermissionPolicy.hasPermission(MembershipRole.MANAGER, TenantPermission.PRODUCT_DEACTIVATE)).isTrue();
        assertThat(RolePermissionPolicy.hasPermission(MembershipRole.MANAGER, TenantPermission.ORDER_CANCEL)).isTrue();
        assertThat(RolePermissionPolicy.hasPermission(MembershipRole.MANAGER, TenantPermission.MEMBER_READ)).isTrue();
        assertThat(RolePermissionPolicy.hasPermission(MembershipRole.MANAGER, TenantPermission.MEMBER_INVITE)).isFalse();
        assertThat(RolePermissionPolicy.hasPermission(MembershipRole.MANAGER, TenantPermission.TENANT_UPDATE)).isFalse();

        // MEMBER can read/create/update orders, cannot cancel orders or mutate products
        assertThat(RolePermissionPolicy.hasPermission(MembershipRole.MEMBER, TenantPermission.ORDER_READ)).isTrue();
        assertThat(RolePermissionPolicy.hasPermission(MembershipRole.MEMBER, TenantPermission.ORDER_CREATE)).isTrue();
        assertThat(RolePermissionPolicy.hasPermission(MembershipRole.MEMBER, TenantPermission.ORDER_UPDATE)).isTrue();
        assertThat(RolePermissionPolicy.hasPermission(MembershipRole.MEMBER, TenantPermission.ORDER_CANCEL)).isFalse();
        assertThat(RolePermissionPolicy.hasPermission(MembershipRole.MEMBER, TenantPermission.PRODUCT_CREATE)).isFalse();

        // VIEWER is strictly read-only
        assertThat(RolePermissionPolicy.hasPermission(MembershipRole.VIEWER, TenantPermission.TENANT_READ)).isTrue();
        assertThat(RolePermissionPolicy.hasPermission(MembershipRole.VIEWER, TenantPermission.PRODUCT_READ)).isTrue();
        assertThat(RolePermissionPolicy.hasPermission(MembershipRole.VIEWER, TenantPermission.ORDER_READ)).isTrue();
        assertThat(RolePermissionPolicy.hasPermission(MembershipRole.VIEWER, TenantPermission.ORDER_CREATE)).isFalse();
        assertThat(RolePermissionPolicy.hasPermission(MembershipRole.VIEWER, TenantPermission.MEMBER_READ)).isFalse();
    }
}
