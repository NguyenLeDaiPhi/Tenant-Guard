package com.tenant.service.outbox.service;

import com.tenant.service.outbox.entity.OutboxStatus;
import com.tenant.service.outbox.repository.OutboxEventRepository;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.stereotype.Component;

import java.time.Duration;

@Component
public class OutboxMetrics {

    private final Counter claimedCounter;
    private final Counter publishedCounter;
    private final Counter failedCounter;
    private final Counter retriedCounter;
    private final Counter expiredLeasesCounter;
    private final Counter permanentlyFailedCounter;
    private final Timer publishLatencyTimer;

    public OutboxMetrics(MeterRegistry meterRegistry, OutboxEventRepository outboxEventRepository) {
        Gauge.builder("tenant.outbox.pending.count", outboxEventRepository,
                        repo -> repo.countByStatus(OutboxStatus.PENDING))
                .description("Number of pending outbox events awaiting publication")
                .register(meterRegistry);

        this.claimedCounter = Counter.builder("tenant.outbox.events.claimed")
                .description("Total outbox events claimed by relay workers")
                .register(meterRegistry);
        this.publishedCounter = Counter.builder("tenant.outbox.events.published")
                .description("Total outbox events confirmed published to RabbitMQ")
                .register(meterRegistry);
        this.failedCounter = Counter.builder("tenant.outbox.events.failed")
                .description("Total outbox event publication failures")
                .register(meterRegistry);
        this.retriedCounter = Counter.builder("tenant.outbox.events.retried")
                .description("Total outbox event retries scheduled")
                .register(meterRegistry);
        this.expiredLeasesCounter = Counter.builder("tenant.outbox.leases.expired")
                .description("Total expired outbox processing leases reclaimed")
                .register(meterRegistry);
        this.permanentlyFailedCounter = Counter.builder("tenant.outbox.events.permanently_failed")
                .description("Total outbox events that exhausted max attempts and entered FAILED state")
                .register(meterRegistry);
        this.publishLatencyTimer = Timer.builder("tenant.outbox.publish.latency")
                .description("Latency of publishing outbox events to RabbitMQ including publisher confirm")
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
