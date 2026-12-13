package com.tenant.service.provisioning.repository;

import com.tenant.service.provisioning.entity.TenantProvisioning;
import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;
import java.util.UUID;

public interface TenantProvisioningRepository extends JpaRepository<TenantProvisioning, UUID> {

    Optional<TenantProvisioning> findByTenantId(UUID tenantId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT tp FROM TenantProvisioning tp WHERE tp.tenantId = :tenantId")
    Optional<TenantProvisioning> findByTenantIdForUpdate(@Param("tenantId") UUID tenantId);
}
