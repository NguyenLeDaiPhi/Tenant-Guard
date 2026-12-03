package com.tenant.service.outbox.service;

import com.tenant.service.config.RabbitMqProperties;
import com.tenant.service.outbox.config.OutboxProperties;
import com.tenant.service.outbox.entity.OutboxEvent;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.concurrent.TimeUnit;

@Component
public class RabbitMqOutboxEventPublisher implements OutboxEventPublisher {

    private final RabbitTemplate rabbitTemplate;
    private final RabbitMqProperties rabbitProperties;
    private final OutboxProperties outboxProperties;

    public RabbitMqOutboxEventPublisher(
            RabbitTemplate rabbitTemplate,
            RabbitMqProperties rabbitProperties,
            OutboxProperties outboxProperties) {
        this.rabbitTemplate = rabbitTemplate;
        this.rabbitProperties = rabbitProperties;
        this.outboxProperties = outboxProperties;
    }

    @Override
    public void publish(OutboxEvent event) {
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
            rabbitTemplate.send(
                    rabbitProperties.exchange(),
                    rabbitProperties.routingKey(),
                    message,
                    correlationData);

            CorrelationData.Confirm confirm = correlationData.getFuture()
                    .get(outboxProperties.publishTimeout().toMillis(), TimeUnit.MILLISECONDS);

            if (confirm == null || !confirm.isAck()) {
                String reason = confirm != null ? confirm.getReason() : "null confirm";
                throw new OutboxPublishException("Broker nacked outbox event: " + reason);
            }
            if (correlationData.getReturned() != null) {
                throw new OutboxPublishException(
                        "Broker returned unroutable message: replyCode="
                                + correlationData.getReturned().getReplyCode()
                                + ", replyText=" + correlationData.getReturned().getReplyText());
            }
        } catch (OutboxPublishException ex) {
            throw ex;
        } catch (Exception ex) {
            if (ex instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            throw new OutboxPublishException("Failed to publish outbox event " + event.getId(), ex);
        }
    }
}
