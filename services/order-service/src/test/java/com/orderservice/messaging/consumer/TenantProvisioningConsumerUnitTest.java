package com.orderservice.messaging.consumer;

import com.orderservice.messaging.config.OrderProvisioningProperties;
import com.orderservice.messaging.event.ProvisioningEventValidator;
import com.orderservice.platform.entity.ProvisioningStatus;
import com.orderservice.tenancy.provisioning.OrderProvisioningMetrics;
import com.orderservice.tenancy.provisioning.ProvisioningResult;
import com.orderservice.tenancy.provisioning.TenantProvisioningException;
import com.orderservice.tenancy.provisioning.TenantProvisioningService;
import com.rabbitmq.client.Channel;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.dao.QueryTimeoutException;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class TenantProvisioningConsumerUnitTest {

    private ProvisioningEventValidator validator;
    private TenantProvisioningService provisioningService;
    private DeadLetterPublisher deadLetterPublisher;
    private TenantProvisioningConsumer consumer;
    private Channel channel;

    @BeforeEach
    void setUp() {
        validator = new ProvisioningEventValidator(JsonMapper.builder().build());
        provisioningService = mock(TenantProvisioningService.class);
        deadLetterPublisher = mock(DeadLetterPublisher.class);
        OrderProvisioningProperties props = new OrderProvisioningProperties(
                Duration.ofMinutes(5),
                new OrderProvisioningProperties.Consumer(3, Duration.ofMillis(10), Duration.ofMillis(20)),
                null);
        OrderProvisioningMetrics metrics = new OrderProvisioningMetrics(new SimpleMeterRegistry());
        consumer = new TenantProvisioningConsumer(validator, provisioningService, deadLetterPublisher, props, metrics);
        channel = mock(Channel.class);
    }

    @Test
    void invalidPayloadRoutesToDlqAndAcknowledgesWithoutCallingService() throws Exception {
        MessageProperties mp = new MessageProperties();
        mp.setDeliveryTag(10L);
        Message msg = new Message("{\"eventType\":\"Unknown\"}".getBytes(StandardCharsets.UTF_8), mp);

        consumer.onMessage(msg, channel);

        verifyNoInteractions(provisioningService);
        verify(deadLetterPublisher).sendToDeadLetter(eq(msg), eq("MISSING_FIELD"), any());
        verify(channel).basicAck(10L, false);
    }

    @Test
    void transientFailureRetriesAndSucceedsBeforeExhaustion() throws Exception {
        UUID eventId = UUID.randomUUID();
        UUID tenantId = UUID.randomUUID();
        UUID requestId = UUID.randomUUID();
        Message msg = validMessage(21L, eventId, tenantId, requestId);

        when(provisioningService.provisionFromEvent(eventId, "TenantProvisioningRequested", tenantId, requestId))
                .thenThrow(new QueryTimeoutException("Temporary timeout"))
                .thenReturn(new ProvisioningResult(tenantId, ProvisioningStatus.READY, "tenant_x", "2", null, "ok"));

        consumer.onMessage(msg, channel);

        verify(provisioningService, times(2))
                .provisionFromEvent(eventId, "TenantProvisioningRequested", tenantId, requestId);
        verifyNoInteractions(deadLetterPublisher);
        verify(channel).basicAck(21L, false);
    }

    @Test
    void exhaustedTransientRetriesRouteToDeadLetter() throws Exception {
        UUID eventId = UUID.randomUUID();
        UUID tenantId = UUID.randomUUID();
        UUID requestId = UUID.randomUUID();
        Message msg = validMessage(31L, eventId, tenantId, requestId);

        when(provisioningService.provisionFromEvent(eventId, "TenantProvisioningRequested", tenantId, requestId))
                .thenThrow(new TenantProvisioningException(
                        tenantId, "PROVISIONING", "PROVISIONING_LOCKED", "locked", true, null));

        consumer.onMessage(msg, channel);

        verify(provisioningService, times(3))
                .provisionFromEvent(eventId, "TenantProvisioningRequested", tenantId, requestId);
        verify(deadLetterPublisher).sendToDeadLetter(eq(msg), eq("PROVISIONING_LOCKED"), any());
        verify(channel).basicAck(31L, false);
    }

    @Test
    void durableMigrationFailureAcknowledgesMessageWithoutDeadLettering() throws Exception {
        UUID eventId = UUID.randomUUID();
        UUID tenantId = UUID.randomUUID();
        UUID requestId = UUID.randomUUID();
        Message msg = validMessage(41L, eventId, tenantId, requestId);

        when(provisioningService.provisionFromEvent(eventId, "TenantProvisioningRequested", tenantId, requestId))
                .thenThrow(new TenantProvisioningException(
                        tenantId, "FAILED", "TENANT_SCHEMA_MIGRATION_FAILED", "migration failed", false, null));

        consumer.onMessage(msg, channel);

        verify(provisioningService, times(1))
                .provisionFromEvent(eventId, "TenantProvisioningRequested", tenantId, requestId);
        verifyNoInteractions(deadLetterPublisher);
        verify(channel).basicAck(41L, false);
    }

    private static Message validMessage(long deliveryTag, UUID eventId, UUID tenantId, UUID requestId) {
        String body = """
                {
                  "eventId": "%s",
                  "eventType": "TenantProvisioningRequested",
                  "eventVersion": 1,
                  "occurredAt": "2026-12-04T08:00:00Z",
                  "payload": {
                    "tenantId": "%s",
                    "provisioningRequestId": "%s"
                  }
                }
                """.formatted(eventId, tenantId, requestId);
        MessageProperties mp = new MessageProperties();
        mp.setDeliveryTag(deliveryTag);
        return new Message(body.getBytes(StandardCharsets.UTF_8), mp);
    }
}
