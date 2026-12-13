package com.orderservice.test;

import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.RabbitMQContainer;

public abstract class OrderServiceRabbitMqTestBase extends OrderServiceTestContainerBase {

    public static final RabbitMQContainer RABBITMQ = new RabbitMQContainer("rabbitmq:3.13-alpine");

    static {
        RABBITMQ.start();
    }

    @DynamicPropertySource
    static void configureRabbitProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.rabbitmq.host", RABBITMQ::getHost);
        registry.add("spring.rabbitmq.port", RABBITMQ::getAmqpPort);
        registry.add("spring.rabbitmq.username", RABBITMQ::getAdminUsername);
        registry.add("spring.rabbitmq.password", RABBITMQ::getAdminPassword);
        registry.add("spring.rabbitmq.publisher-confirm-type", () -> "correlated");
        registry.add("spring.rabbitmq.publisher-returns", () -> "true");
        registry.add("spring.rabbitmq.listener.simple.auto-startup", () -> "true");
        registry.add("spring.rabbitmq.dynamic", () -> "true");
        registry.add("order.provisioning.consumer.max-attempts", () -> "3");
        registry.add("order.provisioning.consumer.initial-backoff", () -> "PT0.05S");
        registry.add("order.provisioning.consumer.max-backoff", () -> "PT0.1S");
        registry.add("order.outbox.relay.enabled", () -> "false");
    }
}
