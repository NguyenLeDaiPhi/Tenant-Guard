package com.tenant.service.config;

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
public class RabbitMqProvisioningConfiguration {

    @Bean
    TopicExchange TenantExchange(RabbitMqProperties properties) {
        return new TopicExchange(properties.exchange(), true, false);
    }

    @Bean
    Queue TenantQueue(RabbitMqProperties properties) {
        return QueueBuilder.durable(properties.queue()).build();
    }

    @Bean
    Binding TenantBinding(
            Queue RabbitQueue,
            TopicExchange RabbitExchange,
            RabbitMqProperties properties) {
        return BindingBuilder.bind(RabbitQueue)
                .to(RabbitExchange)
                .with(properties.routingKey());
    }

    @Bean
    RabbitTemplate rabbitTemplate(ConnectionFactory connectionFactory) {
        RabbitTemplate template = new RabbitTemplate(connectionFactory);
        template.setMandatory(true);
        return template;
    }
}
