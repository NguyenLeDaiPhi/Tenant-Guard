package com.orderservice.platform.repository;

import com.orderservice.platform.entity.OutboxEvent;
import com.orderservice.platform.entity.OutboxStatus;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;

public interface OutboxEventRepository extends JpaRepository<OutboxEvent, UUID> {

    @Query(value = """
            SELECT *
            FROM order_service.outbox_events
            WHERE (status = 'PENDING' AND next_retry_at <= :now)
               OR (status = 'PROCESSING' AND lock_expires_at <= :now)
            ORDER BY created_at ASC
            LIMIT :limit
            FOR UPDATE SKIP LOCKED
            """, nativeQuery = true)
    List<OutboxEvent> findEligibleForUpdateSkipLocked(
            @Param("now") OffsetDateTime now,
            @Param("limit") int limit);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(value = """
            UPDATE order_service.outbox_events
            SET status = 'PUBLISHED',
                published_at = :publishedAt,
                lock_owner = NULL,
                lock_expires_at = NULL,
                last_error = NULL
            WHERE id = :id
              AND status = 'PROCESSING'
              AND lock_owner = :lockOwner
              AND lock_version = :lockVersion
            """, nativeQuery = true)
    int markPublishedIfOwned(
            @Param("id") UUID id,
            @Param("lockOwner") String lockOwner,
            @Param("lockVersion") long lockVersion,
            @Param("publishedAt") OffsetDateTime publishedAt);

    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(value = """
            UPDATE order_service.outbox_events
            SET status = :nextStatus,
                attempt_count = :attemptCount,
                next_retry_at = :nextRetryAt,
                lock_owner = NULL,
                lock_expires_at = NULL,
                last_error = :lastError
            WHERE id = :id
              AND status = 'PROCESSING'
              AND lock_owner = :lockOwner
              AND lock_version = :lockVersion
            """, nativeQuery = true)
    int recordFailureIfOwned(
            @Param("id") UUID id,
            @Param("lockOwner") String lockOwner,
            @Param("lockVersion") long lockVersion,
            @Param("nextStatus") String nextStatus,
            @Param("attemptCount") int attemptCount,
            @Param("nextRetryAt") OffsetDateTime nextRetryAt,
            @Param("lastError") String lastError);

    long countByStatus(OutboxStatus status);

    List<OutboxEvent> findAllByAggregateTypeAndAggregateIdOrderByCreatedAtAsc(String aggregateType, UUID aggregateId);

    boolean existsByAggregateTypeAndAggregateIdAndEventType(String aggregateType, UUID aggregateId, String eventType);
}
