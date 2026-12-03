package com.tenant.service.outbox.service;

import com.tenant.service.outbox.config.OutboxProperties;
import com.tenant.service.outbox.entity.OutboxEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.List;

@Component
public class OutboxRelayWorker {

    private static final Logger log = LoggerFactory.getLogger(OutboxRelayWorker.class);

    private final OutboxClaimService claimService;
    private final OutboxEventPublisher eventPublisher;
    private final OutboxProperties properties;
    private final OutboxMetrics metrics;

    public OutboxRelayWorker(
            OutboxClaimService claimService,
            OutboxEventPublisher eventPublisher,
            OutboxProperties properties,
            OutboxMetrics metrics) {
        this.claimService = claimService;
        this.eventPublisher = eventPublisher;
        this.properties = properties;
        this.metrics = metrics;
    }

    public int relayAvailableBatch() {
        Instant now = Instant.now();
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
                Instant finished = Instant.now();
                claimService.markPublished(event.getId(), finished);
                metrics.recordPublished(Duration.between(start, finished));
                publishedCount++;
                log.info("Published outbox event: eventId={}, aggregateId={}, eventType={}, version={}",
                        event.getId(), event.getAggregateId(), event.getEventType(), event.getEventVersion());
            } catch (Exception ex) {
                log.warn("Error publishing outbox event: eventId={}, aggregateId={}, reason={}",
                        event.getId(), event.getAggregateId(), ex.getMessage());
                claimService.recordFailure(
                        event.getId(),
                        properties.maxAttempts(),
                        properties.initialBackoff(),
                        properties.maxBackoff(),
                        Instant.now(),
                        ex.getMessage());
            }
        }
        return publishedCount;
    }
}
