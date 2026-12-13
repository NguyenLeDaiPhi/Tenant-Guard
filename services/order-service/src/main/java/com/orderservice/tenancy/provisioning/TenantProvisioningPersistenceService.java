package com.orderservice.tenancy.provisioning;

import com.orderservice.messaging.config.OrderProvisioningProperties;
import com.orderservice.messaging.event.TenantProvisioningCompletedEvent;
import com.orderservice.messaging.event.TenantProvisioningFailedEvent;
import com.orderservice.platform.entity.OutboxEvent;
import com.orderservice.platform.entity.OutboxStatus;
import com.orderservice.platform.entity.ProcessedEvent;
import com.orderservice.platform.entity.ProvisioningStatus;
import com.orderservice.platform.entity.TenantSchemaRegistry;
import com.orderservice.platform.repository.OutboxEventRepository;
import com.orderservice.platform.repository.ProcessedEventRepository;
import com.orderservice.platform.repository.TenantSchemaRegistryRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;

/**
 * Coordinates short, atomic database transactions for Order Service provisioning state,
 * event idempotency ({@code processed_events}), and transactional outbox persistence.
 *
 * <p>PostgreSQL DDL and Flyway migrations intentionally execute outside these transactions
 * so locks on platform metadata tables are never held during schema migrations or broker I/O.
 */
@Service
public class TenantProvisioningPersistenceService {

    private static final Logger log = LoggerFactory.getLogger(TenantProvisioningPersistenceService.class);
    private static final String AGGREGATE_TYPE_TENANT = "TENANT";

    private final TenantSchemaRegistryRepository registryRepository;
    private final ProcessedEventRepository processedEventRepository;
    private final OutboxEventRepository outboxEventRepository;
    private final OrderProvisioningProperties provisioningProperties;
    private final ObjectMapper objectMapper;

    public TenantProvisioningPersistenceService(
            TenantSchemaRegistryRepository registryRepository,
            ProcessedEventRepository processedEventRepository,
            OutboxEventRepository outboxEventRepository,
            OrderProvisioningProperties provisioningProperties,
            ObjectMapper objectMapper) {
        this.registryRepository = registryRepository;
        this.processedEventRepository = processedEventRepository;
        this.outboxEventRepository = outboxEventRepository;
        this.provisioningProperties = provisioningProperties;
        this.objectMapper = objectMapper;
    }

    public enum BeginAction {
        PROCEED,
        ALREADY_PROCESSED,
        ALREADY_READY
    }

    public record BeginResult(BeginAction action, ProvisioningResult existingResult) {}

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public BeginResult beginProvisioning(
            UUID tenantId,
            String schemaName,
            String provisioningRequestId,
            UUID eventId,
            String eventType) {

        if (eventId != null && processedEventRepository.existsById(eventId)) {
            Optional<TenantSchemaRegistry> current = registryRepository.findByTenantId(tenantId);
            ProvisioningResult existingResult = current.map(reg -> toResult(
                    reg,
                    reg.getProvisioningStatus() == ProvisioningStatus.READY
                            ? "Tenant schema already provisioned (duplicate event ignored)."
                            : "Duplicate provisioning event ignored."))
                    .orElse(new ProvisioningResult(
                            tenantId, ProvisioningStatus.READY, schemaName, null, null,
                            "Duplicate provisioning event ignored."));
            return new BeginResult(BeginAction.ALREADY_PROCESSED, existingResult);
        }

        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        registryRepository.insertPendingIfAbsent(tenantId, schemaName, provisioningRequestId, eventId, now);

        TenantSchemaRegistry reg = registryRepository.findByTenantIdForUpdate(tenantId)
                .orElseThrow(() -> new IllegalStateException("Registry row missing after upsert for tenant " + tenantId));

        if (reg.getProvisioningStatus() == ProvisioningStatus.READY) {
            if (eventId != null) {
                recordProcessedEventIfAbsent(eventId, eventType, tenantId, provisioningRequestId, "ALREADY_READY", now);
                emitCompletionOutboxIfNeeded(reg, tenantId, provisioningRequestId, now);
            }
            return new BeginResult(BeginAction.ALREADY_READY, new ProvisioningResult(
                    tenantId,
                    ProvisioningStatus.READY,
                    schemaName,
                    reg.getSchemaVersion(),
                    null,
                    "Tenant schema already provisioned (idempotent)."));
        }

        boolean leaseExpired = reg.getProvisioningStatus() == ProvisioningStatus.PROVISIONING
                && reg.getUpdatedAt() != null
                && reg.getUpdatedAt().plus(provisioningProperties.leaseDuration()).isBefore(now);

        if (reg.getProvisioningStatus() == ProvisioningStatus.PROVISIONING && !leaseExpired) {
            throw new TenantProvisioningException(
                    tenantId,
                    "PROVISIONING",
                    "PROVISIONING_LOCKED",
                    "Another provisioning operation is in progress for this tenant. Retry shortly.",
                    true,
                    null);
        }

        if (leaseExpired) {
            log.warn("Recovering stale PROVISIONING record after expired lease: tenantId={}, previousRequestId={}, eventId={}",
                    tenantId, reg.getProvisioningRequestId(), eventId);
        }

        ProvisioningStateMachine.requireCanStart(reg.getProvisioningStatus(), leaseExpired);

        reg.setProvisioningStatus(ProvisioningStatus.PROVISIONING);
        reg.setSchemaName(schemaName);
        reg.setProvisioningRequestId(provisioningRequestId);
        reg.setLastEventId(eventId);
        reg.setSchemaVersion(null);
        reg.setErrorCode(null);
        reg.setErrorMessage(null);
        reg.setStartedAt(now);
        reg.setUpdatedAt(now);
        registryRepository.saveAndFlush(reg);

        return new BeginResult(BeginAction.PROCEED, null);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public ProvisioningResult completeSuccess(
            UUID tenantId,
            String schemaName,
            String provisioningRequestId,
            UUID eventId,
            String eventType,
            String schemaVersion) {

        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        TenantSchemaRegistry reg = registryRepository.findByTenantIdForUpdate(tenantId)
                .orElseThrow(() -> new IllegalStateException("Registry row missing during completion for tenant " + tenantId));

        if (reg.getProvisioningStatus() == ProvisioningStatus.READY) {
            if (eventId != null) {
                recordProcessedEventIfAbsent(eventId, eventType, tenantId, provisioningRequestId, "ALREADY_READY", now);
            }
            return new ProvisioningResult(
                    tenantId,
                    ProvisioningStatus.READY,
                    reg.getSchemaName(),
                    reg.getSchemaVersion(),
                    null,
                    "Tenant schema already provisioned (idempotent).");
        }

        ProvisioningStateMachine.requireCanComplete(reg.getProvisioningStatus());

        reg.setProvisioningStatus(ProvisioningStatus.READY);
        reg.setSchemaName(schemaName);
        reg.setSchemaVersion(schemaVersion);
        reg.setProvisioningRequestId(provisioningRequestId);
        if (eventId != null) {
            reg.setLastEventId(eventId);
        }
        reg.setErrorCode(null);
        reg.setErrorMessage(null);
        reg.setCompletedAt(now);
        reg.setUpdatedAt(now);
        registryRepository.saveAndFlush(reg);

        if (eventId != null) {
            recordProcessedEventIfAbsent(eventId, eventType, tenantId, provisioningRequestId, "READY", now);
        }

        UUID requestUuid = parseUuidOrNull(provisioningRequestId);
        if (requestUuid != null) {
            UUID outboxEventId = UUID.randomUUID();
            TenantProvisioningCompletedEvent completedEvent = TenantProvisioningCompletedEvent.of(
                    outboxEventId,
                    tenantId,
                    requestUuid,
                    now.toInstant());
            saveOutboxEvent(outboxEventId, tenantId, TenantProvisioningCompletedEvent.EVENT_TYPE,
                    TenantProvisioningCompletedEvent.CURRENT_VERSION, completedEvent, now);
        }

        return new ProvisioningResult(
                tenantId,
                ProvisioningStatus.READY,
                schemaName,
                schemaVersion,
                null,
                "Tenant schema provisioned successfully.");
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW)
    public void completeFailure(
            UUID tenantId,
            String provisioningRequestId,
            UUID eventId,
            String eventType,
            String errorCode,
            String safeMessage,
            boolean recordProcessedAndOutbox) {

        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        Optional<TenantSchemaRegistry> existing = registryRepository.findByTenantIdForUpdate(tenantId);

        if (existing.isPresent()) {
            TenantSchemaRegistry reg = existing.get();
            if (!ProvisioningStateMachine.canFail(reg.getProvisioningStatus())) {
                log.warn("Ignoring failure update because tenant schema is already READY: tenantId={}, eventId={}, errorCode={}",
                        tenantId, eventId, errorCode);
                if (recordProcessedAndOutbox && eventId != null) {
                    recordProcessedEventIfAbsent(
                            eventId, eventType, tenantId, provisioningRequestId, "IGNORED_ALREADY_READY", now);
                }
                return;
            }
            reg.setProvisioningStatus(ProvisioningStatus.FAILED);
            reg.setErrorCode(errorCode);
            reg.setErrorMessage(truncate(safeMessage, 1000));
            if (eventId != null) {
                reg.setLastEventId(eventId);
            }
            reg.setUpdatedAt(now);
            registryRepository.saveAndFlush(reg);
        }

        if (recordProcessedAndOutbox) {
            if (eventId != null) {
                recordProcessedEventIfAbsent(eventId, eventType, tenantId, provisioningRequestId, "FAILED", now);
            }
            UUID requestUuid = parseUuidOrNull(provisioningRequestId);
            if (requestUuid != null) {
                UUID outboxEventId = UUID.randomUUID();
                TenantProvisioningFailedEvent failedEvent = TenantProvisioningFailedEvent.of(
                        outboxEventId,
                        tenantId,
                        requestUuid,
                        errorCode,
                        truncate(safeMessage, 500),
                        now.toInstant());
                saveOutboxEvent(outboxEventId, tenantId, TenantProvisioningFailedEvent.EVENT_TYPE,
                        TenantProvisioningFailedEvent.CURRENT_VERSION, failedEvent, now);
            }
        }
    }

    private void emitCompletionOutboxIfNeeded(
            TenantSchemaRegistry reg,
            UUID tenantId,
            String provisioningRequestId,
            OffsetDateTime now) {
        UUID requestUuid = parseUuidOrNull(provisioningRequestId);
        if (requestUuid == null) {
            return;
        }
        boolean sameRequestId = provisioningRequestId.equals(reg.getProvisioningRequestId());
        boolean alreadyEmittedForTenant = outboxEventRepository.existsByAggregateTypeAndAggregateIdAndEventType(
                AGGREGATE_TYPE_TENANT, tenantId, TenantProvisioningCompletedEvent.EVENT_TYPE);
        if (sameRequestId && alreadyEmittedForTenant) {
            return;
        }

        UUID outboxEventId = UUID.randomUUID();
        TenantProvisioningCompletedEvent completedEvent = TenantProvisioningCompletedEvent.of(
                outboxEventId,
                tenantId,
                requestUuid,
                now.toInstant());
        saveOutboxEvent(outboxEventId, tenantId, TenantProvisioningCompletedEvent.EVENT_TYPE,
                TenantProvisioningCompletedEvent.CURRENT_VERSION, completedEvent, now);
    }

    private void recordProcessedEventIfAbsent(
            UUID eventId,
            String eventType,
            UUID tenantId,
            String provisioningRequestId,
            String outcome,
            OffsetDateTime now) {
        if (processedEventRepository.existsById(eventId)) {
            return;
        }
        processedEventRepository.saveAndFlush(ProcessedEvent.builder()
                .eventId(eventId)
                .eventType(eventType != null ? eventType : "TenantProvisioningRequested")
                .tenantId(tenantId)
                .provisioningRequestId(provisioningRequestId)
                .outcome(outcome)
                .processedAt(now)
                .build());
    }

    private void saveOutboxEvent(
            UUID outboxEventId,
            UUID tenantId,
            String eventType,
            int eventVersion,
            Object eventObject,
            OffsetDateTime now) {
        String payload = objectMapper.writeValueAsString(eventObject);
        outboxEventRepository.saveAndFlush(OutboxEvent.builder()
                .id(outboxEventId)
                .aggregateType(AGGREGATE_TYPE_TENANT)
                .aggregateId(tenantId)
                .eventType(eventType)
                .eventVersion(eventVersion)
                .payload(payload)
                .status(OutboxStatus.PENDING)
                .attemptCount(0)
                .createdAt(now)
                .nextRetryAt(now)
                .lockVersion(0L)
                .build());
    }

    private static UUID parseUuidOrNull(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(value.trim());
        } catch (IllegalArgumentException ex) {
            return null;
        }
    }

    private static ProvisioningResult toResult(TenantSchemaRegistry reg, String message) {
        return new ProvisioningResult(
                reg.getTenantId(),
                reg.getProvisioningStatus(),
                reg.getSchemaName(),
                reg.getSchemaVersion(),
                reg.getErrorCode(),
                message);
    }

    private static String truncate(String value, int maxLength) {
        if (value == null || value.isBlank()) {
            return "Tenant schema provisioning failed.";
        }
        return value.length() <= maxLength ? value : value.substring(0, maxLength);
    }
}
