package com.orderservice.messaging.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

@ConfigurationProperties(prefix = "order.provisioning")
public record OrderProvisioningProperties(
        Duration leaseDuration,
        Consumer consumer,
        Rabbitmq rabbitmq
) {
    public OrderProvisioningProperties {
        if (leaseDuration == null || leaseDuration.isNegative() || leaseDuration.isZero()) {
            leaseDuration = Duration.ofMinutes(5);
        }
        if (consumer == null) {
            consumer = new Consumer(3, Duration.ofSeconds(1), Duration.ofSeconds(10));
        }
        if (rabbitmq == null) {
            rabbitmq = new Rabbitmq(null, null, null, null, null, null, null, null, null, null, null, null, null);
        }
    }

    public record Consumer(
            int maxAttempts,
            Duration initialBackoff,
            Duration maxBackoff
    ) {
        public Consumer {
            if (maxAttempts <= 0) {
                maxAttempts = 3;
            }
            if (initialBackoff == null || initialBackoff.isNegative() || initialBackoff.isZero()) {
                initialBackoff = Duration.ofSeconds(1);
            }
            if (maxBackoff == null || maxBackoff.isNegative() || maxBackoff.isZero()) {
                maxBackoff = Duration.ofSeconds(10);
            }
        }
    }

    public record Rabbitmq(
            String requestExchange,
            String requestQueue,
            String requestRoutingKey,
            String requestDlx,
            String requestDlq,
            String requestDlqRoutingKey,
            String resultExchange,
            String resultCompletedRoutingKey,
            String resultFailedRoutingKey,
            String resultQueue,
            String resultDlx,
            String resultDlq,
            String resultDlqRoutingKey
    ) {
        public Rabbitmq {
            if (requestExchange == null || requestExchange.isBlank()) {
                requestExchange = "tenantguard.provisioning";
            }
            if (requestQueue == null || requestQueue.isBlank()) {
                requestQueue = "order.tenant-provisioning";
            }
            if (requestRoutingKey == null || requestRoutingKey.isBlank()) {
                requestRoutingKey = "tenant.provisioning.requested";
            }
            if (requestDlx == null || requestDlx.isBlank()) {
                requestDlx = "tenantguard.provisioning.dlx";
            }
            if (requestDlq == null || requestDlq.isBlank()) {
                requestDlq = "order.tenant-provisioning.dlq";
            }
            if (requestDlqRoutingKey == null || requestDlqRoutingKey.isBlank()) {
                requestDlqRoutingKey = "tenant.provisioning.requested.dlq";
            }
            if (resultExchange == null || resultExchange.isBlank()) {
                resultExchange = "order.events";
            }
            if (resultCompletedRoutingKey == null || resultCompletedRoutingKey.isBlank()) {
                resultCompletedRoutingKey = "order.provisioning.completed";
            }
            if (resultFailedRoutingKey == null || resultFailedRoutingKey.isBlank()) {
                resultFailedRoutingKey = "order.provisioning.failed";
            }
            if (resultQueue == null || resultQueue.isBlank()) {
                resultQueue = "tenant.provisioning-result.queue";
            }
            if (resultDlx == null || resultDlx.isBlank()) {
                resultDlx = "order.events.dlx";
            }
            if (resultDlq == null || resultDlq.isBlank()) {
                resultDlq = "tenant.provisioning-result.dlq";
            }
            if (resultDlqRoutingKey == null || resultDlqRoutingKey.isBlank()) {
                resultDlqRoutingKey = "order.provisioning.result.dlq";
            }
        }
    }
}
