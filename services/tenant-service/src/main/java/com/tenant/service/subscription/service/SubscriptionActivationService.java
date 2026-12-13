package com.tenant.service.subscription.service;

import com.tenant.service.common.exception.ConflictException;
import com.tenant.service.common.exception.ResourceNotFoundException;
import com.tenant.service.outbox.entity.OutboxEvent;
import com.tenant.service.outbox.entity.OutboxStatus;
import com.tenant.service.outbox.repository.OutboxEventRepository;
import com.tenant.service.provisioning.entity.ProvisioningStatus;
import com.tenant.service.provisioning.entity.TenantProvisioning;
import com.tenant.service.provisioning.event.TenantProvisioningRequestedEvent;
import com.tenant.service.provisioning.repository.TenantProvisioningRepository;
import com.tenant.service.subscription.entity.TenantSubscription;
import com.tenant.service.subscription.entity.TenantSubscriptionStatus;
import com.tenant.service.subscription.repository.TenantSubscriptionRepository;
import com.tenant.service.tenant.entity.Tenant;
import com.tenant.service.tenant.entity.TenantStatus;
import com.tenant.service.tenant.repository.TenantRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.util.UUID;

/**
 * Activates a pending-payment subscription upon confirmed payment and atomically
 * initiates Order Service schema provisioning via the Transactional Outbox.
 */
@Service
public class SubscriptionActivationService {

    private static final Logger log = LoggerFactory.getLogger(SubscriptionActivationService.class);
    private static final String AGGREGATE_TYPE_TENANT = "TENANT";

    private final TenantRepository tenantRepository;
    private final TenantSubscriptionRepository subscriptionRepository;
    private final TenantProvisioningRepository tenantProvisioningRepository;
    private final OutboxEventRepository outboxEventRepository;
    private final ObjectMapper objectMapper;

    public SubscriptionActivationService(
            TenantRepository tenantRepository,
            TenantSubscriptionRepository subscriptionRepository,
            TenantProvisioningRepository tenantProvisioningRepository,
            OutboxEventRepository outboxEventRepository,
            ObjectMapper objectMapper) {
        this.tenantRepository = tenantRepository;
        this.subscriptionRepository = subscriptionRepository;
        this.tenantProvisioningRepository = tenantProvisioningRepository;
        this.outboxEventRepository = outboxEventRepository;
        this.objectMapper = objectMapper;
    }

    @Transactional
    public void activateAfterPaymentConfirmation(UUID tenantId, String paymentReference) {
        if (paymentReference == null || paymentReference.isBlank()) {
            throw new IllegalArgumentException("paymentReference must not be blank");
        }

        Tenant tenant = tenantRepository.findById(tenantId)
                .filter(t -> t.getStatus() == TenantStatus.ACTIVE)
                .orElseThrow(ResourceNotFoundException::new);

        TenantSubscription subscription = subscriptionRepository.findByTenantIdForUpdate(tenant.getId())
                .orElseThrow(ResourceNotFoundException::new);

        if (subscription.getStatus() == TenantSubscriptionStatus.ACTIVE) {
            log.info("Subscription already ACTIVE for tenantId={}; skipping duplicate activation", tenantId);
            return;
        }

        if (subscription.getStatus() != TenantSubscriptionStatus.PENDING_PAYMENT) {
            throw new ConflictException(
                    "Cannot activate subscription from status " + subscription.getStatus());
        }

        Instant now = Instant.now();
        subscription.setStatus(TenantSubscriptionStatus.ACTIVE);
        subscription.setStartedAt(now);
        subscription.setUpdatedAt(now);
        subscriptionRepository.saveAndFlush(subscription);

        if (tenantProvisioningRepository.findByTenantId(tenantId).isPresent()) {
            log.info("Provisioning record already exists for tenantId={} during subscription activation", tenantId);
            return;
        }

        UUID provisioningRequestId = UUID.randomUUID();
        tenantProvisioningRepository.saveAndFlush(TenantProvisioning.builder()
                .id(provisioningRequestId)
                .tenantId(tenantId)
                .status(ProvisioningStatus.PENDING)
                .createdAt(now)
                .updatedAt(now)
                .build());

        UUID eventId = UUID.randomUUID();
        TenantProvisioningRequestedEvent event = TenantProvisioningRequestedEvent.of(
                eventId, tenantId, provisioningRequestId, now);
        String payload = objectMapper.writeValueAsString(event);

        outboxEventRepository.saveAndFlush(OutboxEvent.builder()
                .id(eventId)
                .aggregateType(AGGREGATE_TYPE_TENANT)
                .aggregateId(tenantId)
                .eventType(TenantProvisioningRequestedEvent.EVENT_TYPE)
                .eventVersion(TenantProvisioningRequestedEvent.CURRENT_VERSION)
                .payload(payload)
                .status(OutboxStatus.PENDING)
                .attemptCount(0)
                .createdAt(now)
                .nextRetryAt(now)
                .lockVersion(0L)
                .build());

        log.info("Activated paid subscription and queued provisioning outbox event: tenantId={}, provisioningRequestId={}, eventId={}",
                tenantId, provisioningRequestId, eventId);
    }
}
