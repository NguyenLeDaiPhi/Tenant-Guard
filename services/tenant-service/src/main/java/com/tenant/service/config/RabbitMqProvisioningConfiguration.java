package com.tenant.service.config;

import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.QueueBuilder;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class RabbitMqProvisioningConfiguration {

    @Bean("tenantExchange")
    TopicExchange tenantExchange(RabbitMqProperties properties) {
        return new TopicExchange(properties.exchange(), true, false);
    }

    @Bean("tenantQueue")
    Queue tenantQueue(RabbitMqProperties properties) {
        return QueueBuilder.durable(properties.queue()).build();
    }

    @Bean("tenantBinding")
    Binding tenantBinding(
            @Qualifier("tenantQueue") Queue tenantQueue,
            @Qualifier("tenantExchange") TopicExchange tenantExchange,
            RabbitMqProperties properties) {
        return BindingBuilder.bind(tenantQueue)
                .to(tenantExchange)
                .with(properties.routingKey());
    }

    @Bean("orderEventsExchange")
    TopicExchange orderEventsExchange(RabbitMqProperties properties) {
        return new TopicExchange(properties.resultExchange(), true, false);
    }

    @Bean("provisioningResultQueue")
    Queue provisioningResultQueue(RabbitMqProperties properties) {
        return QueueBuilder.durable(properties.resultQueue())
                .deadLetterExchange(properties.resultDlx())
                .deadLetterRoutingKey(properties.resultDlqRoutingKey())
                .build();
    }

    @Bean("provisioningCompletedBinding")
    Binding provisioningCompletedBinding(
            @Qualifier("provisioningResultQueue") Queue provisioningResultQueue,
            @Qualifier("orderEventsExchange") TopicExchange orderEventsExchange,
            RabbitMqProperties properties) {
        return BindingBuilder.bind(provisioningResultQueue)
                .to(orderEventsExchange)
                .with(properties.resultCompletedRoutingKey());
    }

    @Bean("provisioningFailedBinding")
    Binding provisioningFailedBinding(
            @Qualifier("provisioningResultQueue") Queue provisioningResultQueue,
            @Qualifier("orderEventsExchange") TopicExchange orderEventsExchange,
            RabbitMqProperties properties) {
        return BindingBuilder.bind(provisioningResultQueue)
                .to(orderEventsExchange)
                .with(properties.resultFailedRoutingKey());
    }

    @Bean("orderEventsDeadLetterExchange")
    TopicExchange orderEventsDeadLetterExchange(RabbitMqProperties properties) {
        return new TopicExchange(properties.resultDlx(), true, false);
    }

    @Bean("provisioningResultDeadLetterQueue")
    Queue provisioningResultDeadLetterQueue(RabbitMqProperties properties) {
        return QueueBuilder.durable(properties.resultDlq()).build();
    }

    @Bean("provisioningResultDeadLetterBinding")
    Binding provisioningResultDeadLetterBinding(
            @Qualifier("provisioningResultDeadLetterQueue") Queue provisioningResultDeadLetterQueue,
            @Qualifier("orderEventsDeadLetterExchange") TopicExchange orderEventsDeadLetterExchange,
            RabbitMqProperties properties) {
        return BindingBuilder.bind(provisioningResultDeadLetterQueue)
                .to(orderEventsDeadLetterExchange)
                .with(properties.resultDlqRoutingKey());
    }

    @Bean
    RabbitTemplate rabbitTemplate(ConnectionFactory connectionFactory) {
        RabbitTemplate template = new RabbitTemplate(connectionFactory);
        template.setMandatory(true);
        return template;
    }
}
