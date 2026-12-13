package com.orderservice.messaging.outbox;

import com.orderservice.platform.entity.OutboxEvent;
import com.orderservice.platform.entity.OutboxStatus;
import com.orderservice.platform.repository.OutboxEventRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

@Service
public class OrderOutboxClaimService {

    private static final Logger log = LoggerFactory.getLogger(OrderOutboxClaimService.class);
    private static final int MAX_ERROR_LENGTH = 1000;

    private final OutboxEventRepository outboxEventRepository;
    private final OrderOutboxMetrics metrics;

    public OrderOutboxClaimService(
            OutboxEventRepository outboxEventRepository,
            OrderOutboxMetrics metrics) {
        this.outboxEventRepository = outboxEventRepository;
        this.metrics = metrics;
    }

    @Transactional
    public List<OutboxEvent> claimBatch(String workerId, int batchSize, Duration leaseDuration, OffsetDateTime now) {
        List<OutboxEvent> eligible = outboxEventRepository.findEligibleForUpdateSkipLocked(now, batchSize);
        if (eligible.isEmpty()) {
            return List.of();
        }

        int expiredLeases = 0;
        OffsetDateTime leaseExpiresAt = now.plus(leaseDuration);
        for (OutboxEvent event : eligible) {
            if (event.getStatus() == OutboxStatus.PROCESSING) {
                expiredLeases++;
                log.warn("Reclaiming expired Order outbox lease: eventId={}, tenantId={}, previousOwner={}, lockVersion={}",
                        event.getId(), event.getAggregateId(), event.getLockOwner(), event.getLockVersion());
            }
            event.setStatus(OutboxStatus.PROCESSING);
            event.setLockOwner(workerId);
            event.setLockExpiresAt(leaseExpiresAt);
            event.setLockVersion(event.getLockVersion() + 1);
        }

        List<OutboxEvent> claimed = outboxEventRepository.saveAllAndFlush(eligible);
        metrics.recordClaimed(claimed.size());
        metrics.recordExpiredLeasesRecovered(expiredLeases);
        return claimed;
    }

    @Transactional
    public boolean markPublished(UUID eventId, String lockOwner, long lockVersion, OffsetDateTime publishedAt) {
        int updated = outboxEventRepository.markPublishedIfOwned(eventId, lockOwner, lockVersion, publishedAt);
        if (updated == 0) {
            log.warn("Stale worker skipped markPublished for Order outbox event: eventId={}, lockOwner={}, lockVersion={}",
                    eventId, lockOwner, lockVersion);
            return false;
        }
        return true;
    }

    @Transactional
    public boolean recordFailure(
            UUID eventId,
            String lockOwner,
            long lockVersion,
            int maxAttempts,
            Duration initialBackoff,
            Duration maxBackoff,
            OffsetDateTime now,
            String errorMessage) {

        OutboxEvent event = outboxEventRepository.findById(eventId)
                .orElseThrow(() -> new IllegalStateException("Order outbox event not found: " + eventId));

        if (event.getStatus() != OutboxStatus.PROCESSING
                || !lockOwner.equals(event.getLockOwner())
                || event.getLockVersion() != lockVersion) {
            log.warn("Stale worker skipped recordFailure for Order outbox event: eventId={}, lockOwner={}, lockVersion={}",
                    eventId, lockOwner, lockVersion);
            return false;
        }

        int nextAttempt = event.getAttemptCount() + 1;
        String safeError = truncate(errorMessage);
        String nextStatus;
        OffsetDateTime nextRetryAt;

        if (nextAttempt >= maxAttempts) {
            nextStatus = OutboxStatus.FAILED.name();
            nextRetryAt = event.getNextRetryAt();
        } else {
            nextStatus = OutboxStatus.PENDING.name();
            nextRetryAt = now.plus(computeBackoff(nextAttempt, initialBackoff, maxBackoff));
        }

        int updated = outboxEventRepository.recordFailureIfOwned(
                eventId, lockOwner, lockVersion, nextStatus, nextAttempt, nextRetryAt, safeError);
        if (updated == 0) {
            log.warn("Stale worker lost lease before recording failure: eventId={}, lockOwner={}, lockVersion={}",
                    eventId, lockOwner, lockVersion);
            return false;
        }

        metrics.recordFailure();
        if (nextAttempt >= maxAttempts) {
            metrics.recordPermanentlyFailed();
            log.error("Order outbox event permanently FAILED after {} attempts: eventId={}, tenantId={}, eventType={}",
                    nextAttempt, eventId, event.getAggregateId(), event.getEventType());
        } else {
            metrics.recordRetry();
            log.warn("Order outbox publication failed (attempt {}/{}), retry at {}: eventId={}, tenantId={}",
                    nextAttempt, maxAttempts, nextRetryAt, eventId, event.getAggregateId());
        }
        return true;
    }

    static Duration computeBackoff(int attemptCount, Duration initialBackoff, Duration maxBackoff) {
        int shift = Math.min(Math.max(attemptCount - 1, 0), 20);
        long multiplier = 1L << shift;
        Duration delay = initialBackoff.multipliedBy(multiplier);
        return delay.compareTo(maxBackoff) > 0 ? maxBackoff : delay;
    }

    private static String truncate(String message) {
        if (message == null || message.isBlank()) {
            return "Unknown publication error";
        }
        return message.length() <= MAX_ERROR_LENGTH ? message : message.substring(0, MAX_ERROR_LENGTH);
    }
}
