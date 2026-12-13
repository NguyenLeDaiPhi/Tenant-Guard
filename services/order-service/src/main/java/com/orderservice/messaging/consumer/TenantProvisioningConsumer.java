package com.orderservice.messaging.consumer;

import com.orderservice.messaging.config.OrderProvisioningProperties;
import com.orderservice.messaging.event.ProvisioningEventValidationException;
import com.orderservice.messaging.event.ProvisioningEventValidator;
import com.orderservice.messaging.event.TenantProvisioningRequestedEvent;
import com.orderservice.tenancy.provisioning.OrderProvisioningMetrics;
import com.orderservice.tenancy.provisioning.ProvisioningResult;
import com.orderservice.tenancy.provisioning.TenantProvisioningException;
import com.orderservice.tenancy.provisioning.TenantProvisioningService;
import com.rabbitmq.client.Channel;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.CannotCreateTransactionException;

import java.io.IOException;
import java.time.Duration;

@Component
public class TenantProvisioningConsumer {

    private static final Logger log = LoggerFactory.getLogger(TenantProvisioningConsumer.class);

    private final ProvisioningEventValidator validator;
    private final TenantProvisioningService provisioningService;
    private final DeadLetterPublisher deadLetterPublisher;
    private final OrderProvisioningProperties provisioningProperties;
    private final OrderProvisioningMetrics metrics;

    public TenantProvisioningConsumer(
            ProvisioningEventValidator validator,
            TenantProvisioningService provisioningService,
            DeadLetterPublisher deadLetterPublisher,
            OrderProvisioningProperties provisioningProperties,
            OrderProvisioningMetrics metrics) {
        this.validator = validator;
        this.provisioningService = provisioningService;
        this.deadLetterPublisher = deadLetterPublisher;
        this.provisioningProperties = provisioningProperties;
        this.metrics = metrics;
    }

    @RabbitListener(queues = "${order.provisioning.rabbitmq.request-queue:order.tenant-provisioning}")
    public void onMessage(Message message, Channel channel) throws IOException {
        long deliveryTag = message.getMessageProperties().getDeliveryTag();

        TenantProvisioningRequestedEvent event;
        try {
            event = validator.parseAndValidateRequested(message.getBody());
        } catch (ProvisioningEventValidationException ex) {
            metrics.recordConsumerFailure();
            metrics.recordConsumerDlq();    
            log.warn("Rejected invalid provisioning event: errorCode={}, reason={}",     
                    ex.getErrorCode(), ex.getMessage());
            deadLetterPublisher.sendToDeadLetter(message, ex.getErrorCode(), ex.getMessage());
            channel.basicAck(deliveryTag, false);
            return;
        }

        int maxAttempts = provisioningProperties.consumer().maxAttempts();
        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            try {
                ProvisioningResult result = provisioningService.provisionFromEvent(
                        event.eventId(),
                        event.eventType(),
                        event.payload().tenantId(),
                        event.payload().provisioningRequestId());

                channel.basicAck(deliveryTag, false);
                log.info("Acknowledged provisioning event: eventId={}, tenantId={}, provisioningRequestId={}, status={}, attemptCount={}",
                        event.eventId(),
                        event.payload().tenantId(),
                        event.payload().provisioningRequestId(),
                        result.provisioningStatus(),
                        attempt);
                return;

            } catch (TenantProvisioningException ex) {
                if (!ex.isConflict()) {
                    // Non-conflict provisioning failure: state + processed_events + TenantProvisioningFailed outbox
                    // were durably recorded by TenantProvisioningService before throwing.
                    metrics.recordConsumerFailure();
                    channel.basicAck(deliveryTag, false);
                    log.warn("Acknowledged after durable provisioning failure recording: eventId={}, tenantId={}, provisioningRequestId={}, errorCode={}, attemptCount={}",
                            event.eventId(),
                            event.payload().tenantId(),
                            event.payload().provisioningRequestId(),
                            ex.getErrorCode(),
                            attempt);
                    return;
                }
                handleTransientFailure(message, channel, deliveryTag, event, attempt, maxAttempts,
                        ex.getErrorCode(), ex.getMessage());
                if (attempt >= maxAttempts) {
                    return;
                }

            } catch (DataAccessException | CannotCreateTransactionException ex) {
                handleTransientFailure(message, channel, deliveryTag, event, attempt, maxAttempts,
                        "TRANSIENT_DATABASE_ERROR", "Temporary database failure during provisioning");
                if (attempt >= maxAttempts) {
                    return;
                }

            } catch (Exception ex) {
                metrics.recordConsumerFailure();
                metrics.recordConsumerDlq();
                log.error("Unexpected non-recoverable error consuming provisioning event: eventId={}, tenantId={}, provisioningRequestId={}",
                        event.eventId(), event.payload().tenantId(), event.payload().provisioningRequestId(), ex);
                deadLetterPublisher.sendToDeadLetter(message, "UNEXPECTED_CONSUMER_ERROR",
                        "Unexpected error during provisioning consumption");
                channel.basicAck(deliveryTag, false);
                return;
            }
        }
    }

    private void handleTransientFailure(
            Message message,
            Channel channel,
            long deliveryTag,
            TenantProvisioningRequestedEvent event,
            int attempt,
            int maxAttempts,
            String errorCode,
            String reason) throws IOException {
        metrics.recordConsumerFailure();
        if (attempt < maxAttempts) {
            Duration backoff = computeBackoff(
                    attempt,
                    provisioningProperties.consumer().initialBackoff(),
                    provisioningProperties.consumer().maxBackoff());
            log.warn("Transient failure consuming provisioning event (attempt {}/{}), retrying in {} ms: eventId={}, tenantId={}, provisioningRequestId={}, errorCode={}",
                    attempt, maxAttempts, backoff.toMillis(),
                    event.eventId(), event.payload().tenantId(), event.payload().provisioningRequestId(), errorCode);
            sleepQuietly(backoff);
        } else {
            metrics.recordConsumerDlq();
            log.error("Exhausted {} consumer retry attempts, routing to DLQ: eventId={}, tenantId={}, provisioningRequestId={}, errorCode={}",
                    maxAttempts, event.eventId(), event.payload().tenantId(),
                    event.payload().provisioningRequestId(), errorCode);
            deadLetterPublisher.sendToDeadLetter(message, errorCode, reason);
            channel.basicAck(deliveryTag, false);
        }
    }

    static Duration computeBackoff(int attempt, Duration initialBackoff, Duration maxBackoff) {
        int shift = Math.min(Math.max(attempt - 1, 0), 10);
        Duration delay = initialBackoff.multipliedBy(1L << shift);
        return delay.compareTo(maxBackoff) > 0 ? maxBackoff : delay;
    }

    private static void sleepQuietly(Duration duration) {
        try {
            Thread.sleep(duration.toMillis());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Consumer retry backoff interrupted", ex);
        }
    }
}
