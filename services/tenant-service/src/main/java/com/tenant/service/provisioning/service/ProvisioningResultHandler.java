package com.tenant.service.provisioning.service;

import com.tenant.service.provisioning.entity.ProcessedEvent;
import com.tenant.service.provisioning.entity.ProvisioningStatus;
import com.tenant.service.provisioning.entity.TenantProvisioning;
import com.tenant.service.provisioning.event.TenantProvisioningCompletedEvent;
import com.tenant.service.provisioning.event.TenantProvisioningFailedEvent;
import com.tenant.service.provisioning.repository.ProcessedEventRepository;
import com.tenant.service.provisioning.repository.TenantProvisioningRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.UUID;

@Service
public class ProvisioningResultHandler {

    private static final Logger log = LoggerFactory.getLogger(ProvisioningResultHandler.class);

    private final TenantProvisioningRepository tenantProvisioningRepository;
    private final ProcessedEventRepository processedEventRepository;
    private final TenantProvisioningResultMetrics metrics;

    public ProvisioningResultHandler(
            TenantProvisioningRepository tenantProvisioningRepository,
            ProcessedEventRepository processedEventRepository,
            TenantProvisioningResultMetrics metrics) {
        this.tenantProvisioningRepository = tenantProvisioningRepository;
        this.processedEventRepository = processedEventRepository;
        this.metrics = metrics;
    }

    @Transactional
    public void handle(ProvisioningResultEventValidator.ValidatedResult result) {
        switch (result) {
            case ProvisioningResultEventValidator.CompletedResult completed -> handleCompleted(completed.event());
            case ProvisioningResultEventValidator.FailedResult failed -> handleFailed(failed.event());
        }
    }

    @Transactional
    public void handleCompleted(TenantProvisioningCompletedEvent event) {
        UUID eventId = event.eventId();
        UUID tenantId = event.payload().tenantId();
        UUID requestId = event.payload().provisioningRequestId();

        if (processedEventRepository.existsById(eventId)) {
            metrics.recordDuplicate();
            log.info("Duplicate provisioning completion event ignored: eventId={}, tenantId={}, provisioningRequestId={}",
                    eventId, tenantId, requestId);
            return;
        }

        TenantProvisioning provisioning = requireMatchingProvisioning(tenantId, requestId);
        Instant now = Instant.now();

        if (TenantProvisioningStateMachine.applyCompletion(provisioning.getStatus())) {
            provisioning.setStatus(ProvisioningStatus.READY);
            provisioning.setFailureCode(null);
            provisioning.setLastError(null);
            provisioning.setCompletedAt(now);
            provisioning.setUpdatedAt(now);
            tenantProvisioningRepository.saveAndFlush(provisioning);
            metrics.recordReady();
            log.info("Tenant provisioning marked READY: eventId={}, tenantId={}, provisioningRequestId={}, provisioningStatus={}",
                    eventId, tenantId, requestId, ProvisioningStatus.READY);
        } else {
            metrics.recordDuplicate();
            log.info("Tenant provisioning already READY (duplicate completion ignored): eventId={}, tenantId={}, provisioningRequestId={}",
                    eventId, tenantId, requestId);
        }

        recordProcessedEvent(eventId, event.eventType(), tenantId, requestId, now);
    }

    @Transactional
    public void handleFailed(TenantProvisioningFailedEvent event) {
        UUID eventId = event.eventId();
        UUID tenantId = event.payload().tenantId();
        UUID requestId = event.payload().provisioningRequestId();

        if (processedEventRepository.existsById(eventId)) {
            metrics.recordDuplicate();
            log.info("Duplicate provisioning failure event ignored: eventId={}, tenantId={}, provisioningRequestId={}",
                    eventId, tenantId, requestId);
            return;
        }

        TenantProvisioning provisioning = requireMatchingProvisioning(tenantId, requestId);
        Instant now = Instant.now();

        if (TenantProvisioningStateMachine.applyFailure(provisioning.getStatus())) {
            provisioning.setStatus(ProvisioningStatus.FAILED);
            provisioning.setFailureCode(truncate(event.payload().failureCode(), 100));
            provisioning.setLastError(truncate(event.payload().failureMessage(), 1000));
            provisioning.setUpdatedAt(now);
            tenantProvisioningRepository.saveAndFlush(provisioning);
            metrics.recordFailed();
            log.warn("Tenant provisioning marked FAILED: eventId={}, tenantId={}, provisioningRequestId={}, failureCode={}, provisioningStatus={}",
                    eventId, tenantId, requestId, provisioning.getFailureCode(), ProvisioningStatus.FAILED);
        } else {
            metrics.recordDuplicate();
            log.warn("Ignoring stale provisioning failure event because tenant is already READY: eventId={}, tenantId={}, provisioningRequestId={}",
                    eventId, tenantId, requestId);
        }

        recordProcessedEvent(eventId, event.eventType(), tenantId, requestId, now);
    }

    private TenantProvisioning requireMatchingProvisioning(UUID tenantId, UUID provisioningRequestId) {
        TenantProvisioning provisioning = tenantProvisioningRepository.findByTenantIdForUpdate(tenantId)
                .orElseThrow(() -> new ProvisioningResultRejectedException(
                        "PROVISIONING_NOT_FOUND",
                        "No provisioning record found for tenantId=" + tenantId));

        if (!provisioning.getId().equals(provisioningRequestId)) {
            throw new ProvisioningResultRejectedException(
                    "REQUEST_ID_MISMATCH",
                    "Provisioning request ID mismatch for tenantId=" + tenantId);
        }
        return provisioning;
    }

    private void recordProcessedEvent(
            UUID eventId,
            String eventType,
            UUID tenantId,
            UUID provisioningRequestId,
            Instant now) {
        processedEventRepository.saveAndFlush(ProcessedEvent.builder()
                .eventId(eventId)
                .eventType(eventType)
                .tenantId(tenantId)
                .provisioningRequestId(provisioningRequestId)
                .processedAt(now)
                .build());
    }

    private static String truncate(String value, int maxLength) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return value.length() <= maxLength ? value : value.substring(0, maxLength);
    }
}
