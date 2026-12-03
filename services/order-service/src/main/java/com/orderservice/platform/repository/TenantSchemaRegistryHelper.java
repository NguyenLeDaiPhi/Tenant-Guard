package com.orderservice.platform.repository;

import com.orderservice.platform.entity.ProvisioningStatus;
import com.orderservice.platform.entity.TenantSchemaRegistry;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.UUID;

@Component
public class TenantSchemaRegistryHelper {

    private final TenantSchemaRegistryRepository repository;

    public TenantSchemaRegistryHelper(TenantSchemaRegistryRepository repository) {
        this.repository = repository;
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void recordFailure(UUID tenantId, String errorCode, String errorMessage) {
        repository.findByTenantId(tenantId).ifPresent(reg -> {
            reg.setProvisioningStatus(ProvisioningStatus.FAILED);
            reg.setErrorCode(errorCode);
            reg.setErrorMessage(errorMessage);
            reg.setUpdatedAt(OffsetDateTime.now());
            repository.save(reg);
        });
    }
}
