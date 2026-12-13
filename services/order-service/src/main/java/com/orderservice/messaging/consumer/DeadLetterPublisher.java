package com.orderservice.messaging.consumer;

import com.orderservice.messaging.config.OrderOutboxProperties;
import com.orderservice.messaging.config.OrderProvisioningProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

@Component
public class DeadLetterPublisher {

    private static final Logger log = LoggerFactory.getLogger(DeadLetterPublisher.class);

    private final RabbitTemplate rabbitTemplate;
    private final OrderProvisioningProperties provisioningProperties;
    private final OrderOutboxProperties outboxProperties;

    public DeadLetterPublisher(
            RabbitTemplate rabbitTemplate,
            OrderProvisioningProperties provisioningProperties,
            OrderOutboxProperties outboxProperties) {
        this.rabbitTemplate = rabbitTemplate;
        this.provisioningProperties = provisioningProperties;
        this.outboxProperties = outboxProperties;
    }

    public void sendToDeadLetter(Message originalMessage, String errorCode, String reason) {
        MessageProperties dlqProps = new MessageProperties();
        if (originalMessage.getMessageProperties() != null) {
            dlqProps.setContentType(originalMessage.getMessageProperties().getContentType());
            dlqProps.setContentEncoding(originalMessage.getMessageProperties().getContentEncoding());
            dlqProps.setMessageId(originalMessage.getMessageProperties().getMessageId());
            dlqProps.getHeaders().putAll(originalMessage.getMessageProperties().getHeaders());
        }
        dlqProps.setDeliveryMode(MessageDeliveryMode.PERSISTENT);
        dlqProps.setHeader("x-dlq-error-code", errorCode != null ? errorCode : "UNKNOWN");
        dlqProps.setHeader("x-dlq-reason", sanitize(reason));
        dlqProps.setHeader("x-original-queue", provisioningProperties.rabbitmq().requestQueue());
        dlqProps.setHeader("x-failed-at", Instant.now().toString());

        Message dlqMessage = new Message(originalMessage.getBody(), dlqProps);
        String correlationId = dlqProps.getMessageId() != null ? dlqProps.getMessageId() : UUID.randomUUID().toString();
        CorrelationData correlationData = new CorrelationData("dlq-" + correlationId);

        try {
            rabbitTemplate.send(
                    provisioningProperties.rabbitmq().requestDlx(),
                    provisioningProperties.rabbitmq().requestDlqRoutingKey(),
                    dlqMessage,
                    correlationData);

            CorrelationData.Confirm confirm = correlationData.getFuture()
                    .get(outboxProperties.publishTimeout().toMillis(), TimeUnit.MILLISECONDS);
            if (confirm == null || !confirm.isAck() || correlationData.getReturned() != null) {
                throw new IllegalStateException("Broker did not confirm/route DLQ message");
            }
            log.warn("Routed provisioning message to DLQ: dlq={}, errorCode={}, messageId={}",
                    provisioningProperties.rabbitmq().requestDlq(), errorCode, correlationId);
        } catch (Exception ex) {
            if (ex instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            throw new IllegalStateException("Failed to publish message to dead-letter queue", ex);
        }
    }

    private static String sanitize(String reason) {
        if (reason == null || reason.isBlank()) {
            return "Unprocessable message";
        }
        return reason.length() <= 500 ? reason : reason.substring(0, 500);
    }
}
