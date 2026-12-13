package com.orderservice.messaging.outbox;

import com.orderservice.messaging.config.OrderOutboxProperties;
import com.orderservice.platform.entity.OutboxEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;

@Component
public class OrderOutboxRelayWorker {

    private static final Logger log = LoggerFactory.getLogger(OrderOutboxRelayWorker.class);

    private final OrderOutboxClaimService claimService;
    private final OrderOutboxEventPublisher eventPublisher;
    private final OrderOutboxProperties properties;
    private final OrderOutboxMetrics metrics;

    public OrderOutboxRelayWorker(
            OrderOutboxClaimService claimService,
            OrderOutboxEventPublisher eventPublisher,
            OrderOutboxProperties properties,
            OrderOutboxMetrics metrics) {
        this.claimService = claimService;
        this.eventPublisher = eventPublisher;
        this.properties = properties;
        this.metrics = metrics;
    }

    public int relayAvailableBatch() {
        OffsetDateTime now = OffsetDateTime.now(ZoneOffset.UTC);
        List<OutboxEvent> claimed = claimService.claimBatch(
                properties.workerId(),
                properties.batchSize(),
                properties.leaseDuration(),
                now);

        if (claimed.isEmpty()) {
            return 0;
        }

        int publishedCount = 0;
        for (OutboxEvent event : claimed) {
            Instant start = Instant.now();
            try {
                eventPublisher.publish(event);
                OffsetDateTime finished = OffsetDateTime.now(ZoneOffset.UTC);
                if (claimService.markPublished(event.getId(), event.getLockOwner(), event.getLockVersion(), finished)) {
                    metrics.recordPublished(Duration.between(start, finished.toInstant()));
                    publishedCount++;
                    log.info("Published Order outbox event: eventId={}, tenantId={}, eventType={}, version={}, attemptCount={}",
                            event.getId(), event.getAggregateId(), event.getEventType(),
                            event.getEventVersion(), event.getAttemptCount());
                }
            } catch (Exception ex) {
                log.warn("Error publishing Order outbox event: eventId={}, tenantId={}, eventType={}, attemptCount={}, reason={}",
                        event.getId(), event.getAggregateId(), event.getEventType(),
                        event.getAttemptCount(), ex.getMessage());
                claimService.recordFailure(
                        event.getId(),
                        event.getLockOwner(),
                        event.getLockVersion(),
                        properties.maxAttempts(),
                        properties.initialBackoff(),
                        properties.maxBackoff(),
                        OffsetDateTime.now(ZoneOffset.UTC),
                        ex.getMessage());
            }
        }
        return publishedCount;
    }
}
