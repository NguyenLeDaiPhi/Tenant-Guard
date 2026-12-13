package com.orderservice.messaging.config;

import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class RabbitMQConfig {

    @Bean
    TopicExchange tenantProvisioningRequestExchange(OrderProvisioningProperties properties) {
        return new TopicExchange(properties.rabbitmq().requestExchange(), true, false);
    }

    @Bean
    Queue tenantProvisioningRequestQueue(OrderProvisioningProperties properties) {
        return QueueBuilder.durable(properties.rabbitmq().requestQueue()).build();
    }

    @Bean
    Binding tenantProvisioningRequestBinding(
            Queue tenantProvisioningRequestQueue,
            TopicExchange tenantProvisioningRequestExchange,
            OrderProvisioningProperties properties) {
        return BindingBuilder.bind(tenantProvisioningRequestQueue)
                .to(tenantProvisioningRequestExchange)
                .with(properties.rabbitmq().requestRoutingKey());
    }

    @Bean
    TopicExchange tenantProvisioningDeadLetterExchange(OrderProvisioningProperties properties) {
        return new TopicExchange(properties.rabbitmq().requestDlx(), true, false);
    }

    @Bean
    Queue tenantProvisioningDeadLetterQueue(OrderProvisioningProperties properties) {
        return QueueBuilder.durable(properties.rabbitmq().requestDlq()).build();
    }

    @Bean
    Binding tenantProvisioningDeadLetterBinding(
            Queue tenantProvisioningDeadLetterQueue,
            TopicExchange tenantProvisioningDeadLetterExchange,
            OrderProvisioningProperties properties) {
        return BindingBuilder.bind(tenantProvisioningDeadLetterQueue)
                .to(tenantProvisioningDeadLetterExchange)
                .with(properties.rabbitmq().requestDlqRoutingKey());
    }

    @Bean
    TopicExchange orderEventsExchange(OrderProvisioningProperties properties) {
        return new TopicExchange(properties.rabbitmq().resultExchange(), true, false);
    }

    @Bean
    Queue tenantProvisioningResultQueue(OrderProvisioningProperties properties) {
        return QueueBuilder.durable(properties.rabbitmq().resultQueue())
                .deadLetterExchange(properties.rabbitmq().resultDlx())
                .deadLetterRoutingKey(properties.rabbitmq().resultDlqRoutingKey())
                .build();
    }

    @Bean
    Binding tenantProvisioningCompletedBinding(
            Queue tenantProvisioningResultQueue,
            TopicExchange orderEventsExchange,
            OrderProvisioningProperties properties) {
        return BindingBuilder.bind(tenantProvisioningResultQueue)
                .to(orderEventsExchange)
                .with(properties.rabbitmq().resultCompletedRoutingKey());
    }

    @Bean
    Binding tenantProvisioningFailedBinding(
            Queue tenantProvisioningResultQueue,
            TopicExchange orderEventsExchange,
            OrderProvisioningProperties properties) {
        return BindingBuilder.bind(tenantProvisioningResultQueue)
                .to(orderEventsExchange)
                .with(properties.rabbitmq().resultFailedRoutingKey());
    }

    @Bean
    TopicExchange orderEventsDeadLetterExchange(OrderProvisioningProperties properties) {
        return new TopicExchange(properties.rabbitmq().resultDlx(), true, false);
    }

    @Bean
    Queue tenantProvisioningResultDeadLetterQueue(OrderProvisioningProperties properties) {
        return QueueBuilder.durable(properties.rabbitmq().resultDlq()).build();
    }

    @Bean
    Binding tenantProvisioningResultDeadLetterBinding(
            Queue tenantProvisioningResultDeadLetterQueue,
            TopicExchange orderEventsDeadLetterExchange,
            OrderProvisioningProperties properties) {
        return BindingBuilder.bind(tenantProvisioningResultDeadLetterQueue)
                .to(orderEventsDeadLetterExchange)
                .with(properties.rabbitmq().resultDlqRoutingKey());
    }

    @Bean
    RabbitTemplate rabbitTemplate(ConnectionFactory connectionFactory) {
        RabbitTemplate template = new RabbitTemplate(connectionFactory);
        template.setMandatory(true);
        return template;
    }
}
