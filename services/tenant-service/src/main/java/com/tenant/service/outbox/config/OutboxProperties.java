package com.tenant.service.outbox.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.UUID;

@ConfigurationProperties(prefix = "tenant.outbox")
public record OutboxProperties(
        int batchSize,
        long pollIntervalMs,
        Duration leaseDuration,
        Duration publishTimeout,
        int maxAttempts,
        Duration initialBackoff,
        Duration maxBackoff,
        String workerId
) {
    public OutboxProperties {
        if (batchSize <= 0) {
            batchSize = 20;
        }
        if (pollIntervalMs <= 0) {
            pollIntervalMs = 2000L;
        }
        if (leaseDuration == null || leaseDuration.isNegative() || leaseDuration.isZero()) {
            leaseDuration = Duration.ofSeconds(30);
        }
        if (publishTimeout == null || publishTimeout.isNegative() || publishTimeout.isZero()) {
            publishTimeout = Duration.ofSeconds(5);
        }
        if (maxAttempts <= 0) {
            maxAttempts = 5;
        }
        if (initialBackoff == null || initialBackoff.isNegative() || initialBackoff.isZero()) {
            initialBackoff = Duration.ofSeconds(2);
        }
        if (maxBackoff == null || maxBackoff.isNegative() || maxBackoff.isZero()) {
            maxBackoff = Duration.ofMinutes(5);
        }
        if (workerId == null || workerId.isBlank()) {
            workerId = "relay-" + UUID.randomUUID().toString().substring(0, 8);
        }
    }
}
