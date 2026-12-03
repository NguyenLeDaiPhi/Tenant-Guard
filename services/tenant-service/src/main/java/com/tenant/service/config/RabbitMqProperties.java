package com.tenant.service.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "tenant.provisioning.rabbitmq")
public record RabbitMqProperties(
        String exchange,
        String queue,
        String routingKey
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
    }
}
