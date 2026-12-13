package com.orderservice.messaging.outbox;

import com.orderservice.messaging.config.OrderOutboxProperties;
import com.orderservice.messaging.config.OrderProvisioningProperties;
import com.orderservice.messaging.event.TenantProvisioningCompletedEvent;
import com.orderservice.messaging.event.TenantProvisioningFailedEvent;
import com.orderservice.platform.entity.OutboxEvent;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

@Component
public class RabbitMqOrderOutboxEventPublisher implements OrderOutboxEventPublisher {

    private final RabbitTemplate rabbitTemplate;
    private final OrderProvisioningProperties provisioningProperties;
    private final OrderOutboxProperties outboxProperties;

    public RabbitMqOrderOutboxEventPublisher(
            RabbitTemplate rabbitTemplate,
            OrderProvisioningProperties provisioningProperties,
            OrderOutboxProperties outboxProperties) {
        this.rabbitTemplate = rabbitTemplate;
        this.provisioningProperties = provisioningProperties;
        this.outboxProperties = outboxProperties;
    }

    @Override
    public void publish(OutboxEvent event) {
        String exchange = provisioningProperties.rabbitmq().resultExchange();
        String routingKey = routingKeyFor(event.getEventType());

        MessageProperties messageProperties = new MessageProperties();
        messageProperties.setContentType(MessageProperties.CONTENT_TYPE_JSON);
        messageProperties.setContentEncoding(StandardCharsets.UTF_8.name());
        messageProperties.setDeliveryMode(MessageDeliveryMode.PERSISTENT);
        messageProperties.setMessageId(event.getId().toString());
        messageProperties.setHeader("eventType", event.getEventType());
        messageProperties.setHeader("eventVersion", event.getEventVersion());

        Message message = new Message(event.getPayload().getBytes(StandardCharsets.UTF_8), messageProperties);
        CorrelationData correlationData = new CorrelationData(event.getId().toString());

        try {
            rabbitTemplate.send(exchange, routingKey, message, correlationData);

            CorrelationData.Confirm confirm = correlationData.getFuture()
                    .get(outboxProperties.publishTimeout().toMillis(), TimeUnit.MILLISECONDS);

            if (confirm == null || !confirm.isAck()) {
                String reason = confirm != null ? confirm.getReason() : "null confirm";
                throw new OrderOutboxPublishException("Broker nacked Order outbox event: " + reason);
            }
            if (correlationData.getReturned() != null) {
                throw new OrderOutboxPublishException(
                        "Broker returned unroutable Order outbox message: replyCode="
                                + correlationData.getReturned().getReplyCode()
                                + ", replyText=" + correlationData.getReturned().getReplyText());
            }
        } catch (OrderOutboxPublishException ex) {
            throw ex;
        } catch (Exception ex) {
            if (ex instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            throw new OrderOutboxPublishException("Failed to publish Order outbox event " + event.getId(), ex);
        }
    }

    private String routingKeyFor(String eventType) {
        if (TenantProvisioningCompletedEvent.EVENT_TYPE.equals(eventType)) {
            return provisioningProperties.rabbitmq().resultCompletedRoutingKey();
        }
        if (TenantProvisioningFailedEvent.EVENT_TYPE.equals(eventType)) {
            return provisioningProperties.rabbitmq().resultFailedRoutingKey();
        }
        throw new OrderOutboxPublishException("Unsupported Order outbox eventType: " + eventType);
    }
}
