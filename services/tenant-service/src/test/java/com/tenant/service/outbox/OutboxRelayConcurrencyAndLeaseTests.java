package com.tenant.service.outbox;

import com.tenant.service.outbox.config.OutboxProperties;
import com.tenant.service.outbox.entity.OutboxEvent;
import com.tenant.service.outbox.entity.OutboxStatus;
import com.tenant.service.outbox.repository.OutboxEventRepository;
import com.tenant.service.outbox.service.OutboxClaimService;
import com.tenant.service.outbox.service.OutboxEventPublisher;
import com.tenant.service.outbox.service.OutboxMetrics;
import com.tenant.service.outbox.service.OutboxPublishException;
import com.tenant.service.outbox.service.OutboxRelayWorker;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
class OutboxRelayConcurrencyAndLeaseTests extends OutboxPostgresTestBase {

    @Autowired
    private OutboxEventRepository outboxEventRepository;

    @Autowired
    private OutboxClaimService claimService;

    @Autowired
    private OutboxMetrics metrics;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @DynamicPropertySource
    static void disableRabbitDynamic(DynamicPropertyRegistry registry) {
        registry.add("spring.rabbitmq.dynamic", () -> "false");
    }

    @BeforeEach
    void cleanOutbox() {
        jdbcTemplate.update("DELETE FROM tenant_service.outbox_events");
    }

    @Test
    void pendingEventCanBeClaimedAndPublishedEventIsNotClaimedAgain() {
        Instant now = Instant.now();
        OutboxEvent event = savePendingEvent(UUID.randomUUID(), now.minusSeconds(1));

        List<OutboxEvent> claimed = claimService.claimBatch("worker-1", 10, Duration.ofSeconds(30), now);
        assertThat(claimed).hasSize(1);
        assertThat(claimed.getFirst().getStatus()).isEqualTo(OutboxStatus.PROCESSING);
        assertThat(claimed.getFirst().getLockOwner()).isEqualTo("worker-1");

        // Second claim while lease is valid yields nothing
        List<OutboxEvent> secondClaim = claimService.claimBatch("worker-2", 10, Duration.ofSeconds(30), now.plusSeconds(5));
        assertThat(secondClaim).isEmpty();

        claimService.markPublished(event.getId(), now.plusSeconds(6));

        OutboxEvent published = outboxEventRepository.findById(event.getId()).orElseThrow();
        assertThat(published.getStatus()).isEqualTo(OutboxStatus.PUBLISHED);
        assertThat(published.getPublishedAt()).isNotNull();
        assertThat(published.getLockOwner()).isNull();
        assertThat(published.getLockExpiresAt()).isNull();

        // Published event is never claimed again
        List<OutboxEvent> afterPublish = claimService.claimBatch("worker-1", 10, Duration.ofSeconds(30), now.plusSeconds(60));
        assertThat(afterPublish).isEmpty();
    }

    @Test
    void expiredProcessingLeaseCanBeReclaimed() {
        Instant now = Instant.now();
        OutboxEvent event = savePendingEvent(UUID.randomUUID(), now.minusSeconds(10));

        claimService.claimBatch("crashed-worker", 10, Duration.ofSeconds(5), now.minusSeconds(10));

        // Now is 5 seconds past expiration
        List<OutboxEvent> reclaimed = claimService.claimBatch("recovery-worker", 10, Duration.ofSeconds(30), now);
        assertThat(reclaimed).hasSize(1);
        assertThat(reclaimed.getFirst().getId()).isEqualTo(event.getId());
        assertThat(reclaimed.getFirst().getLockOwner()).isEqualTo("recovery-worker");
    }

    @Test
    void concurrentWorkersDoNotClaimSameUnexpiredEvent() throws Exception {
        Instant now = Instant.now();
        int totalEvents = 12;
        for (int i = 0; i < totalEvents; i++) {
            savePendingEvent(UUID.randomUUID(), now.minusSeconds(1));
        }

        int workers = 4;
        ExecutorService executor = Executors.newFixedThreadPool(workers);
        CountDownLatch startLatch = new CountDownLatch(1);
        CountDownLatch doneLatch = new CountDownLatch(workers);
        List<UUID> allClaimedIds = Collections.synchronizedList(new ArrayList<>());

        for (int w = 0; w < workers; w++) {
            final String workerId = "concurrent-worker-" + w;
            executor.submit(() -> {
                try {
                    startLatch.await();
                    List<OutboxEvent> batch = claimService.claimBatch(workerId, 5, Duration.ofSeconds(30), now);
                    for (OutboxEvent e : batch) {
                        allClaimedIds.add(e.getId());
                    }
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                } finally {
                    doneLatch.countDown();
                }
            });
        }

        startLatch.countDown();
        assertThat(doneLatch.await(15, TimeUnit.SECONDS)).isTrue();
        executor.shutdown();

        Set<UUID> uniqueClaimed = new HashSet<>(allClaimedIds);
        assertThat(allClaimedIds).hasSize(uniqueClaimed.size());
        assertThat(uniqueClaimed).hasSize(totalEvents);
    }

    @Test
    void publicationFailureSchedulesRetryWithBackoffAndEventuallyMarksFailed() {
        Instant t0 = Instant.now();
        OutboxEvent event = savePendingEvent(UUID.randomUUID(), t0.minusSeconds(1));

        OutboxProperties props = new OutboxProperties(
                10, 2000L, Duration.ofSeconds(30), Duration.ofSeconds(5),
                2, Duration.ofSeconds(10), Duration.ofMinutes(1), "test-worker");

        OutboxEventPublisher failingPublisher = e -> {
            throw new OutboxPublishException("Simulated broker outage");
        };

        OutboxRelayWorker worker = new OutboxRelayWorker(claimService, failingPublisher, props, metrics);

        // Attempt 1 fails -> PENDING with nextRetryAt in future
        int published1 = worker.relayAvailableBatch();
        assertThat(published1).isZero();

        OutboxEvent afterAttempt1 = outboxEventRepository.findById(event.getId()).orElseThrow();
        assertThat(afterAttempt1.getStatus()).isEqualTo(OutboxStatus.PENDING);
        assertThat(afterAttempt1.getAttemptCount()).isEqualTo(1);
        assertThat(afterAttempt1.getLastError()).contains("Simulated broker outage");
        assertThat(afterAttempt1.getNextRetryAt()).isAfter(t0);

        // Move nextRetryAt into the past to simulate backoff elapsed
        afterAttempt1.setNextRetryAt(Instant.now().minusSeconds(1));
        outboxEventRepository.saveAndFlush(afterAttempt1);

        // Attempt 2 fails -> maxAttempts (2) reached -> terminal FAILED
        int published2 = worker.relayAvailableBatch();
        assertThat(published2).isZero();

        OutboxEvent afterAttempt2 = outboxEventRepository.findById(event.getId()).orElseThrow();
        assertThat(afterAttempt2.getStatus()).isEqualTo(OutboxStatus.FAILED);
        assertThat(afterAttempt2.getAttemptCount()).isEqualTo(2);

        // Terminal FAILED event is not claimed again
        List<OutboxEvent> afterFailed = claimService.claimBatch("worker-3", 10, Duration.ofSeconds(30), Instant.now().plusSeconds(3600));
        assertThat(afterFailed).isEmpty();
    }

    @Test
    void crashAfterPublishBeforeMarkPublishedResultsInSafeAtLeastOnceRedelivery() {
        Instant now = Instant.now();
        OutboxEvent event = savePendingEvent(UUID.randomUUID(), now.minusSeconds(5));
        AtomicInteger publishCount = new AtomicInteger();
        AtomicBoolean crashBeforeCommit = new AtomicBoolean(true);

        // Simulate worker 1 claiming, publishing, then crashing before markPublished
        List<OutboxEvent> claimed1 = claimService.claimBatch("worker-crash", 10, Duration.ofMillis(100), now);
        assertThat(claimed1).hasSize(1);
        publishCount.incrementAndGet();
        assertThat(crashBeforeCommit.getAndSet(false)).isTrue();

        // Wait for lease to expire and run worker 2
        Instant afterLeaseExpiry = now.plusSeconds(1);
        List<OutboxEvent> claimed2 = claimService.claimBatch("worker-recover", 10, Duration.ofSeconds(30), afterLeaseExpiry);
        assertThat(claimed2).hasSize(1);
        publishCount.incrementAndGet();
        claimService.markPublished(event.getId(), afterLeaseExpiry);

        assertThat(publishCount.get()).isEqualTo(2);
        OutboxEvent finalEvent = outboxEventRepository.findById(event.getId()).orElseThrow();
        assertThat(finalEvent.getStatus()).isEqualTo(OutboxStatus.PUBLISHED);
    }

    @Test
    void staleWorkerCannotMarkPublishedAfterReclaim() {
        Instant t0 = Instant.now().minusSeconds(30);
        OutboxEvent event = savePendingEvent(UUID.randomUUID(), t0);

        OutboxEvent claim1 = claimService.claimBatch("worker-1", 10, Duration.ofSeconds(1), t0).getFirst();
        OutboxEvent claim2 = claimService.claimBatch("worker-2", 10, Duration.ofSeconds(30), t0.plusSeconds(10))
                .getFirst();
        assertThat(claim2.getLockVersion()).isGreaterThan(claim1.getLockVersion());

        boolean staleResult = claimService.markPublished(
                claim1.getId(), claim1.getLockOwner(), claim1.getLockVersion(), Instant.now());
        assertThat(staleResult).isFalse();
        assertThat(outboxEventRepository.findById(event.getId()).orElseThrow().getStatus())
                .isEqualTo(OutboxStatus.PROCESSING);

        boolean ownerResult = claimService.markPublished(
                claim2.getId(), claim2.getLockOwner(), claim2.getLockVersion(), Instant.now());
        assertThat(ownerResult).isTrue();
        assertThat(outboxEventRepository.findById(event.getId()).orElseThrow().getStatus())
                .isEqualTo(OutboxStatus.PUBLISHED);
    }

    private OutboxEvent savePendingEvent(UUID tenantId, Instant nextRetryAt) {
        UUID eventId = UUID.randomUUID();
        return outboxEventRepository.saveAndFlush(OutboxEvent.builder()
                .id(eventId)
                .aggregateType("TENANT")
                .aggregateId(tenantId)
                .eventType("TenantProvisioningRequested")
                .eventVersion(1)
                .payload("""
                        {"eventId":"%s","eventType":"TenantProvisioningRequested","eventVersion":1,"occurredAt":"2026-11-27T08:00:00Z","payload":{"tenantId":"%s","provisioningRequestId":"%s"}}
                        """.formatted(eventId, tenantId, UUID.randomUUID()))
                .status(OutboxStatus.PENDING)
                .attemptCount(0)
                .createdAt(nextRetryAt)
                .nextRetryAt(nextRetryAt)
                .build());
    }
}
