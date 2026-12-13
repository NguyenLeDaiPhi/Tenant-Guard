package com.orderservice.tenancy.provisioning;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import org.springframework.stereotype.Component;

import java.time.Duration;

@Component
public class OrderProvisioningMetrics {

    private final Counter successCounter;
    private final Counter failureCounter;
    private final Counter duplicateCounter;
    private final Counter consumerFailureCounter;
    private final Counter consumerDlqCounter;
    private final Timer provisioningTimer;

    public OrderProvisioningMetrics(MeterRegistry meterRegistry) {
        this.successCounter = Counter.builder("order.provisioning.success")
                .description("Total tenant schemas provisioned successfully")
                .register(meterRegistry);
        this.failureCounter = Counter.builder("order.provisioning.failure")
                .description("Total tenant schema provisioning failures")
                .register(meterRegistry);
        this.duplicateCounter = Counter.builder("order.provisioning.duplicate")
                .description("Total duplicate provisioning requests/events handled idempotently")
                .register(meterRegistry);
        this.consumerFailureCounter = Counter.builder("order.provisioning.consumer.failures")
                .description("Total RabbitMQ provisioning consumer processing failures")
                .register(meterRegistry);
        this.consumerDlqCounter = Counter.builder("order.provisioning.consumer.dlq")
                .description("Total RabbitMQ provisioning messages routed to dead-letter queue")
                .register(meterRegistry);
        this.provisioningTimer = Timer.builder("order.provisioning.duration")
                .description("Duration of tenant schema creation and Flyway migration")
                .register(meterRegistry);
    }

    public void recordSuccess(Duration duration) {
        successCounter.increment();
        provisioningTimer.record(duration);
    }

    public void recordFailure() {
        failureCounter.increment();
    }

    public void recordDuplicate() {
        duplicateCounter.increment();
    }

    public void recordConsumerFailure() {
        consumerFailureCounter.increment();
    }

    public void recordConsumerDlq() {
        consumerDlqCounter.increment();
    }
}
