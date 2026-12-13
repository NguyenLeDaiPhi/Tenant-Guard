package com.orderservice.messaging.outbox;

import com.orderservice.messaging.config.OrderOutboxProperties;
import com.orderservice.platform.entity.OutboxEvent;
import com.orderservice.platform.entity.OutboxStatus;
import com.orderservice.platform.repository.OutboxEventRepository;
import com.orderservice.test.OrderServiceTestContainerBase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
class OrderOutboxRelayIntegrationTest extends OrderServiceTestContainerBase {

    @Autowired
    private OrderOutboxClaimService claimService;

    @Autowired
    private OutboxEventRepository outboxEventRepository;

    @Autowired
    private OrderOutboxMetrics metrics;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @BeforeEach
    void cleanOutbox() {
        jdbcTemplate.update("DELETE FROM order_service.outbox_events");
    }

    @Test
    void staleWorkerCannotMarkPublishedAfterExpiredLeaseReclaim() {
        OffsetDateTime t0 = OffsetDateTime.now(ZoneOffset.UTC).minusSeconds(30);
        OutboxEvent event = savePendingEvent(UUID.randomUUID(), t0);

        // Worker 1 claims with short 1s lease
        List<OutboxEvent> claim1 = claimService.claimBatch("worker-1", 10, Duration.ofSeconds(1), t0);
        assertThat(claim1).hasSize(1);
        OutboxEvent c1 = claim1.getFirst();

        // Worker 2 reclaims after lease expiry
        OffsetDateTime t1 = t0.plusSeconds(10);
        List<OutboxEvent> claim2 = claimService.claimBatch("worker-2", 10, Duration.ofSeconds(30), t1);
        assertThat(claim2).hasSize(1);
        OutboxEvent c2 = claim2.getFirst();
        assertThat(c2.getLockOwner()).isEqualTo("worker-2");
        assertThat(c2.getLockVersion()).isGreaterThan(c1.getLockVersion());

        // Stale worker 1 tries to markPublished with old lockVersion -> rejected cleanly!
        boolean staleMarked = claimService.markPublished(c1.getId(), c1.getLockOwner(), c1.getLockVersion(), t1);
        assertThat(staleMarked).isFalse();

        OutboxEvent stillProcessing = outboxEventRepository.findById(event.getId()).orElseThrow();
        assertThat(stillProcessing.getStatus()).isEqualTo(OutboxStatus.PROCESSING);
        assertThat(stillProcessing.getLockOwner()).isEqualTo("worker-2");

        // Current owner worker 2 succeeds
        boolean ownerMarked = claimService.markPublished(c2.getId(), c2.getLockOwner(), c2.getLockVersion(), t1.plusSeconds(1));
        assertThat(ownerMarked).isTrue();
        assertThat(outboxEventRepository.findById(event.getId()).orElseThrow().getStatus())
                .isEqualTo(OutboxStatus.PUBLISHED);
    }

    @Test
    void relayRetriesPublicationFailuresAndMovesToFailedAtMaxAttempts() {
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC).minusSeconds(5);
        OutboxEvent event = savePendingEvent(UUID.randomUUID(), now);

        OrderOutboxProperties props = new OrderOutboxProperties(
                10, 2000L, Duration.ofSeconds(30), Duration.ofSeconds(5),
                2, Duration.ofSeconds(5), Duration.ofMinutes(1), "failing-worker");
        OrderOutboxEventPublisher failingPublisher = e -> {
            throw new OrderOutboxPublishException("Simulated broker unavailable");
        };

        OrderOutboxRelayWorker worker = new OrderOutboxRelayWorker(claimService, failingPublisher, props, metrics);

        assertThat(worker.relayAvailableBatch()).isZero();
        OutboxEvent afterFirst = outboxEventRepository.findById(event.getId()).orElseThrow();
        assertThat(afterFirst.getStatus()).isEqualTo(OutboxStatus.PENDING);
        assertThat(afterFirst.getAttemptCount()).isEqualTo(1);
        assertThat(afterFirst.getLastError()).contains("Simulated broker unavailable");

        afterFirst.setNextRetryAt(OffsetDateTime.now(ZoneOffset.UTC).minusSeconds(1));
        outboxEventRepository.saveAndFlush(afterFirst);

        assertThat(worker.relayAvailableBatch()).isZero();
        OutboxEvent afterSecond = outboxEventRepository.findById(event.getId()).orElseThrow();
        assertThat(afterSecond.getStatus()).isEqualTo(OutboxStatus.FAILED);
        assertThat(afterSecond.getAttemptCount()).isEqualTo(2);
    }

    private OutboxEvent savePendingEvent(UUID tenantId, OffsetDateTime nextRetryAt) {
        UUID eventId = UUID.randomUUID();
        return outboxEventRepository.saveAndFlush(OutboxEvent.builder()
                .id(eventId)
                .aggregateType("TENANT")
                .aggregateId(tenantId)
                .eventType("TenantProvisioningCompleted")
                .eventVersion(1)
                .payload("""
                        {"eventId":"%s","eventType":"TenantProvisioningCompleted","eventVersion":1,"occurredAt":"2026-12-04T08:05:00Z","payload":{"tenantId":"%s","provisioningRequestId":"%s","status":"READY"}}
                        """.formatted(eventId, tenantId, UUID.randomUUID()))
                .status(OutboxStatus.PENDING)
                .attemptCount(0)
                .createdAt(nextRetryAt)
                .nextRetryAt(nextRetryAt)
                .lockVersion(0L)
                .build());
    }
}
