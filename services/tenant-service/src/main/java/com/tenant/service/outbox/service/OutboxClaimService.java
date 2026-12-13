package com.tenant.service.outbox.service;

import com.tenant.service.outbox.entity.OutboxEvent;
import com.tenant.service.outbox.entity.OutboxStatus;
import com.tenant.service.outbox.repository.OutboxEventRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

@Service
public class OutboxClaimService {

    private static final Logger log = LoggerFactory.getLogger(OutboxClaimService.class);
    private static final int MAX_ERROR_LENGTH = 1000;

    private final OutboxEventRepository outboxEventRepository;
    private final OutboxMetrics metrics;

    public OutboxClaimService(OutboxEventRepository outboxEventRepository, OutboxMetrics metrics) {
        this.outboxEventRepository = outboxEventRepository;
        this.metrics = metrics;
    }

    @Transactional
    public List<OutboxEvent> claimBatch(String workerId, int batchSize, Duration leaseDuration, Instant now) {
        List<OutboxEvent> eligible = outboxEventRepository.findEligibleForUpdateSkipLocked(now, batchSize);
        if (eligible.isEmpty()) {
            return List.of();
        }

        int expiredLeases = 0;
        Instant leaseExpiresAt = now.plus(leaseDuration);
        for (OutboxEvent event : eligible) {
            if (event.getStatus() == OutboxStatus.PROCESSING) {
                expiredLeases++;
                log.warn("Reclaiming expired outbox lease: eventId={}, aggregateId={}, previousOwner={}, lockVersion={}",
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
    public boolean markPublished(UUID eventId, String lockOwner, long lockVersion, Instant publishedAt) {
        OutboxEvent event = outboxEventRepository.findById(eventId)
                .orElseThrow(() -> new IllegalStateException("Outbox event not found: " + eventId));
        if (event.getStatus() == OutboxStatus.PUBLISHED) {
            return false;
        }
        int updated = outboxEventRepository.markPublishedIfOwned(eventId, lockOwner, lockVersion, publishedAt);
        if (updated == 0) {
            log.warn("Stale worker skipped markPublished after lease loss: eventId={}, lockOwner={}, lockVersion={}",
                    eventId, lockOwner, lockVersion);
            return false;
        }
        return true;
    }

    @Transactional
    public void markPublished(UUID eventId, Instant publishedAt) {
        OutboxEvent event = outboxEventRepository.findById(eventId)
                .orElseThrow(() -> new IllegalStateException("Outbox event not found: " + eventId));

        if (event.getStatus() == OutboxStatus.PUBLISHED) {
            return;
        }
        if (event.getStatus() != OutboxStatus.PROCESSING) {
            throw new IllegalStateException(
                    "Invalid outbox transition from " + event.getStatus() + " to PUBLISHED for event " + eventId);
        }

        event.setStatus(OutboxStatus.PUBLISHED);
        event.setPublishedAt(publishedAt);
        event.setLockOwner(null);
        event.setLockExpiresAt(null);
        event.setLastError(null);
        outboxEventRepository.save(event);
    }

    @Transactional
    public boolean recordFailure(
            UUID eventId,
            String lockOwner,
            long lockVersion,
            int maxAttempts,
            Duration initialBackoff,
            Duration maxBackoff,
            Instant now,
            String errorMessage) {
        OutboxEvent event = outboxEventRepository.findById(eventId)
                .orElseThrow(() -> new IllegalStateException("Outbox event not found: " + eventId));

        if (event.getStatus() == OutboxStatus.PUBLISHED || event.getStatus() == OutboxStatus.FAILED) {
            return false;
        }
        if (event.getStatus() != OutboxStatus.PROCESSING
                || !lockOwner.equals(event.getLockOwner())
                || event.getLockVersion() != lockVersion) {
            log.warn("Stale worker skipped recordFailure after lease loss: eventId={}, lockOwner={}, lockVersion={}",
                    eventId, lockOwner, lockVersion);
            return false;
        }

        int nextAttempt = event.getAttemptCount() + 1;
        String safeError = truncate(errorMessage);
        String nextStatus;
        Instant nextRetryAt;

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
            log.error("Outbox event permanently failed after {} attempts: eventId={}, aggregateId={}, eventType={}",
                    nextAttempt, event.getId(), event.getAggregateId(), event.getEventType());
        } else {
            metrics.recordRetry();
            log.warn("Outbox event publication failed (attempt {}/{}), scheduled retry at {}: eventId={}, aggregateId={}",
                    nextAttempt, maxAttempts, nextRetryAt, event.getId(), event.getAggregateId());
        }
        return true;
    }

    @Transactional
    public void recordFailure(
            UUID eventId,
            int maxAttempts,
            Duration initialBackoff,
            Duration maxBackoff,
            Instant now,
            String errorMessage) {
        OutboxEvent event = outboxEventRepository.findById(eventId)
                .orElseThrow(() -> new IllegalStateException("Outbox event not found: " + eventId));

        if (event.getStatus() == OutboxStatus.PUBLISHED || event.getStatus() == OutboxStatus.FAILED) {
            return;
        }
        if (event.getStatus() != OutboxStatus.PROCESSING) {
            throw new IllegalStateException(
                    "Invalid outbox failure transition from " + event.getStatus() + " for event " + eventId);
        }

        int nextAttempt = event.getAttemptCount() + 1;
        event.setAttemptCount(nextAttempt);
        event.setLockOwner(null);
        event.setLockExpiresAt(null);
        event.setLastError(truncate(errorMessage));

        metrics.recordFailure();

        if (nextAttempt >= maxAttempts) {
            event.setStatus(OutboxStatus.FAILED);
            metrics.recordPermanentlyFailed();
            log.error("Outbox event permanently failed after {} attempts: eventId={}, aggregateId={}, eventType={}",
                    nextAttempt, event.getId(), event.getAggregateId(), event.getEventType());
        } else {
            Duration delay = computeBackoff(nextAttempt, initialBackoff, maxBackoff);
            event.setStatus(OutboxStatus.PENDING);
            event.setNextRetryAt(now.plus(delay));
            metrics.recordRetry();
            log.warn("Outbox event publication failed (attempt {}/{}), scheduled retry at {}: eventId={}, aggregateId={}",
                    nextAttempt, maxAttempts, event.getNextRetryAt(), event.getId(), event.getAggregateId());
        }

        outboxEventRepository.save(event);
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
