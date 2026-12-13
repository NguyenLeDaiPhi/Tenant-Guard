package com.tenant.service.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "tenant.provisioning.rabbitmq")
public record RabbitMqProperties(
        String exchange,
        String queue,
        String routingKey,
        String resultExchange,
        String resultQueue,
        String resultCompletedRoutingKey,
        String resultFailedRoutingKey,
        String resultDlx,
        String resultDlq,
        String resultDlqRoutingKey
) {
    public RabbitMqProperties {
        if (exchange == null || exchange.isBlank()) {
            exchange = "tenantguard.provisioning";
        }
        if (queue == null || queue.isBlank()) {
            queue = "order.tenant-provisioning";
        }
        if (routingKey == null || routingKey.isBlank()) {
            routingKey = "tenant.provisioning.requested";
        }
        if (resultExchange == null || resultExchange.isBlank()) {
            resultExchange = "order.events";
        }
        if (resultQueue == null || resultQueue.isBlank()) {
            resultQueue = "tenant.provisioning-result.queue";
        }
        if (resultCompletedRoutingKey == null || resultCompletedRoutingKey.isBlank()) {
            resultCompletedRoutingKey = "order.provisioning.completed";
        }
        if (resultFailedRoutingKey == null || resultFailedRoutingKey.isBlank()) {
            resultFailedRoutingKey = "order.provisioning.failed";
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
