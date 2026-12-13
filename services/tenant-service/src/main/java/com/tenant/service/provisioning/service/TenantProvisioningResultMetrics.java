package com.tenant.service.provisioning.service;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.stereotype.Component;

@Component
public class TenantProvisioningResultMetrics {

    private final Counter readyCounter;
    private final Counter failedCounter;
    private final Counter duplicateCounter;
    private final Counter rejectedCounter;

    public TenantProvisioningResultMetrics(MeterRegistry meterRegistry) {
        this.readyCounter = Counter.builder("tenant.provisioning.result.ready")
                .description("Total provisioning completion events resulting in READY")
                .register(meterRegistry);
        this.failedCounter = Counter.builder("tenant.provisioning.result.failed")
                .description("Total provisioning failure events recorded")
                .register(meterRegistry);
        this.duplicateCounter = Counter.builder("tenant.provisioning.result.duplicate")
                .description("Total duplicate or stale provisioning result events ignored idempotently")
                .register(meterRegistry);
        this.rejectedCounter = Counter.builder("tenant.provisioning.result.rejected")
                .description("Total invalid or mismatched provisioning result messages rejected")
                .register(meterRegistry);
    }

    public void recordReady() {
        readyCounter.increment();
    }

    public void recordFailed() {
        failedCounter.increment();
    }

    public void recordDuplicate() {
        duplicateCounter.increment();
    }

    public void recordRejected() {
        rejectedCounter.increment();
    }
}
