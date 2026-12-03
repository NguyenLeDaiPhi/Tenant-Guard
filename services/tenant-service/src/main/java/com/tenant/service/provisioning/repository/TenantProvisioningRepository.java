package com.tenant.service.provisioning.repository;

import com.tenant.service.provisioning.entity.TenantProvisioning;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface TenantProvisioningRepository extends JpaRepository<TenantProvisioning, UUID> {

    Optional<TenantProvisioning> findByTenantId(UUID tenantId);
}
