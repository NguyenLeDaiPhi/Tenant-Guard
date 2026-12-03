package com.orderservice.platform.repository;

import com.orderservice.platform.entity.ProvisioningStatus;
import com.orderservice.platform.entity.TenantSchemaRegistry;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Repository;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Spring Data JPA repository for {@link TenantSchemaRegistry}.
 *
 * <p>All queries execute against {@code order_service.tenant_schema_registry} via the
 * runtime {@code order_service} role, which holds only DML privileges.
 *
 * <p>Callers must NOT use this repository as an authorization check. Membership and
 * tenant status must be verified with Tenant Service before any schema access (ADR-003).
 */
@Repository
public interface TenantSchemaRegistryRepository
        extends JpaRepository<TenantSchemaRegistry, UUID> {

    /**
     * Looks up the registry entry for the given tenant.
     *
     * @param tenantId the immutable tenant UUID
     * @return the registry row if it exists
     */
    Optional<TenantSchemaRegistry> findByTenantId(UUID tenantId);

    /**
     * Returns {@code true} when the tenant has a registry entry in the requested state.
     * Useful for fast READY checks before acquiring a tenant-schema connection.
     *
     * @param tenantId          the tenant UUID to check
     * @param provisioningStatus the required provisioning state (e.g. {@code READY})
     * @return {@code true} iff a matching row exists
     */
    boolean existsByTenantIdAndProvisioningStatus(UUID tenantId,
                                                  ProvisioningStatus provisioningStatus);

    /**
     * Retrieves all registry entries in a given provisioning state.
     * Primarily used by background provisioning workers to find PENDING or FAILED tenants.
     *
     * @param provisioningStatus the target state to filter on
     * @return list of matching registry entries (may be empty, never {@code null})
     */
    List<TenantSchemaRegistry> findByProvisioningStatus(ProvisioningStatus provisioningStatus);
}
