package com.tenant.service.provisioning.messaging;

import com.rabbitmq.client.Channel;
import com.tenant.service.provisioning.service.ProvisioningResultEventValidator;
import com.tenant.service.provisioning.service.ProvisioningResultHandler;
import com.tenant.service.provisioning.service.ProvisioningResultRejectedException;
import com.tenant.service.provisioning.service.TenantProvisioningResultMetrics;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.CannotCreateTransactionException;

import java.io.IOException;

@Component
public class TenantProvisioningResultListener {

    private static final Logger log = LoggerFactory.getLogger(TenantProvisioningResultListener.class);
    private static final int MAX_TRANSIENT_ATTEMPTS = 3;

    private final ProvisioningResultEventValidator validator;
    private final ProvisioningResultHandler resultHandler;
    private final TenantProvisioningResultMetrics metrics;

    public TenantProvisioningResultListener(
            ProvisioningResultEventValidator validator,
            ProvisioningResultHandler resultHandler,
            TenantProvisioningResultMetrics metrics) {
        this.validator = validator;
        this.resultHandler = resultHandler;
        this.metrics = metrics;
    }

    @RabbitListener(queues = "${tenant.provisioning.rabbitmq.result-queue:tenant.provisioning-result.queue}")
    public void onMessage(Message message, Channel channel) throws IOException {
        long deliveryTag = message.getMessageProperties().getDeliveryTag();

        ProvisioningResultEventValidator.ValidatedResult validated;
        try {
            validated = validator.parseAndValidate(message.getBody());
        } catch (ProvisioningResultRejectedException ex) {
            metrics.recordRejected();
            log.warn("Rejecting invalid provisioning result message to DLQ: errorCode={}, reason={}",
                    ex.getErrorCode(), ex.getMessage());
            channel.basicNack(deliveryTag, false, false);
            return;
        }

        for (int attempt = 1; attempt <= MAX_TRANSIENT_ATTEMPTS; attempt++) {
            try {
                resultHandler.handle(validated);
                channel.basicAck(deliveryTag, false);
                return;
            } catch (ProvisioningResultRejectedException ex) {
                metrics.recordRejected();
                log.warn("Rejecting mismatched/unknown provisioning result to DLQ: errorCode={}, reason={}",
                        ex.getErrorCode(), ex.getMessage());
                channel.basicNack(deliveryTag, false, false);
                return;
            } catch (DataAccessException | CannotCreateTransactionException ex) {
                if (attempt >= MAX_TRANSIENT_ATTEMPTS) {
                    metrics.recordRejected();
                    log.error("Transient DB failure persisted after {} attempts; dead-lettering result message",
                            attempt, ex);
                    channel.basicNack(deliveryTag, false, false);
                    return;
                }
                log.warn("Transient DB error handling provisioning result (attempt {}/{}), retrying shortly",
                        attempt, MAX_TRANSIENT_ATTEMPTS);
                sleepMillis(500L * attempt);
            } catch (Exception ex) {
                metrics.recordRejected();
                log.error("Unexpected error handling provisioning result; routing to DLQ", ex);
                channel.basicNack(deliveryTag, false, false);
                return;
            }
        }
    }

    private static void sleepMillis(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Interrupted during provisioning result retry backoff", ex);
        }
    }
}
