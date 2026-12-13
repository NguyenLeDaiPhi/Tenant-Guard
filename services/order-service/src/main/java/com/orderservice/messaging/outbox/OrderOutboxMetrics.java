package com.orderservice.messaging.outbox;

import com.orderservice.platform.entity.OutboxStatus;
import com.orderservice.platform.repository.OutboxEventRepository;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.stereotype.Component;

import java.time.Duration;

@Component
public class OrderOutboxMetrics {

    private final Counter claimedCounter;
    private final Counter publishedCounter;
    private final Counter failedCounter;
    private final Counter retriedCounter;
    private final Counter expiredLeasesCounter;
    private final Counter permanentlyFailedCounter;
    private final Timer publishLatencyTimer;

    public OrderOutboxMetrics(MeterRegistry meterRegistry, OutboxEventRepository outboxEventRepository) {
        Gauge.builder("order.outbox.pending.count", outboxEventRepository,
                        repo -> repo.countByStatus(OutboxStatus.PENDING))
                .description("Number of pending Order Service outbox events")
                .register(meterRegistry);
        Gauge.builder("order.outbox.failed.count", outboxEventRepository,
                        repo -> repo.countByStatus(OutboxStatus.FAILED))
                .description("Number of permanently failed Order Service outbox events")
                .register(meterRegistry);

        this.claimedCounter = Counter.builder("order.outbox.events.claimed")
                .description("Total Order Service outbox events claimed by relay workers")
                .register(meterRegistry);
        this.publishedCounter = Counter.builder("order.outbox.events.published")
                .description("Total Order Service outbox events confirmed published to RabbitMQ")
                .register(meterRegistry);
        this.failedCounter = Counter.builder("order.outbox.events.failed")
                .description("Total Order Service outbox publication failures")
                .register(meterRegistry);
        this.retriedCounter = Counter.builder("order.outbox.events.retried")
                .description("Total Order Service outbox retries scheduled")
                .register(meterRegistry);
        this.expiredLeasesCounter = Counter.builder("order.outbox.leases.expired")
                .description("Total expired Order Service outbox leases reclaimed")
                .register(meterRegistry);
        this.permanentlyFailedCounter = Counter.builder("order.outbox.events.permanently_failed")
                .description("Total Order Service outbox events that entered FAILED state")
                .register(meterRegistry);
        this.publishLatencyTimer = Timer.builder("order.outbox.publish.latency")
                .description("Latency of Order Service outbox RabbitMQ publication including confirm")
                .register(meterRegistry);
    }

    public void recordClaimed(int count) {
        if (count > 0) {
            claimedCounter.increment(count);
        }
    }

    public void recordExpiredLeasesRecovered(int count) {
        if (count > 0) {
            expiredLeasesCounter.increment(count);
        }
    }

    public void recordPublished(Duration latency) {
        publishedCounter.increment();
        publishLatencyTimer.record(latency);
    }

    public void recordFailure() {
        failedCounter.increment();
    }

    public void recordRetry() {
        retriedCounter.increment();
    }

    public void recordPermanentlyFailed() {
        permanentlyFailedCounter.increment();
    }
}
