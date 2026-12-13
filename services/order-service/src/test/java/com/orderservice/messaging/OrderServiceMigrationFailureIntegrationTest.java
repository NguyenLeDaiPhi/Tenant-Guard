package com.orderservice.messaging;

import com.orderservice.messaging.config.OrderProvisioningProperties;
import com.orderservice.platform.entity.OutboxEvent;
import com.orderservice.platform.entity.OutboxStatus;
import com.orderservice.platform.entity.ProvisioningStatus;
import com.orderservice.platform.entity.TenantSchemaRegistry;
import com.orderservice.platform.repository.OutboxEventRepository;
import com.orderservice.platform.repository.ProcessedEventRepository;
import com.orderservice.platform.repository.TenantSchemaRegistryRepository;
import com.orderservice.test.OrderServiceRabbitMqTestBase;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@TestPropertySource(properties = {
        "order.service.migration.tenant-locations=classpath:db/test-failing-tenant-migration/"
})
class OrderServiceMigrationFailureIntegrationTest extends OrderServiceRabbitMqTestBase {

    @Autowired
    private RabbitTemplate rabbitTemplate;

    @Autowired
    private OrderProvisioningProperties provisioningProperties;

    @Autowired
    private TenantSchemaRegistryRepository registryRepository;

    @Autowired
    private ProcessedEventRepository processedEventRepository;

    @Autowired
    private OutboxEventRepository outboxEventRepository;

    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void flywayMigrationFailureRecordsFailedStateAndInsertsFailureOutboxEvent() throws Exception {
        UUID eventId = UUID.randomUUID();
        UUID tenantId = UUID.randomUUID();
        UUID requestId = UUID.randomUUID();

        String json = """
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

        MessageProperties props = new MessageProperties();
        props.setContentType(MessageProperties.CONTENT_TYPE_JSON);
        props.setDeliveryMode(MessageDeliveryMode.PERSISTENT);
        rabbitTemplate.send(
                provisioningProperties.rabbitmq().requestExchange(),
                provisioningProperties.rabbitmq().requestRoutingKey(),
                new Message(json.getBytes(StandardCharsets.UTF_8), props));

        long deadline = System.currentTimeMillis() + Duration.ofSeconds(10).toMillis();
        while (System.currentTimeMillis() < deadline) {
            if (processedEventRepository.existsById(eventId)) {
                break;
            }
            Thread.sleep(50);
        }

        assertThat(processedEventRepository.existsById(eventId)).isTrue();

        TenantSchemaRegistry registry = registryRepository.findByTenantId(tenantId).orElseThrow();
        assertThat(registry.getProvisioningStatus()).isEqualTo(ProvisioningStatus.FAILED);
        assertThat(registry.getErrorCode()).isEqualTo("TENANT_SCHEMA_MIGRATION_FAILED");
        assertThat(registry.getErrorMessage()).doesNotContain("password", "jdbc:");

        List<OutboxEvent> outboxEvents = outboxEventRepository
                .findAllByAggregateTypeAndAggregateIdOrderByCreatedAtAsc("TENANT", tenantId);
        assertThat(outboxEvents).hasSize(1);
        OutboxEvent outbox = outboxEvents.getFirst();
        assertThat(outbox.getEventType()).isEqualTo("TenantProvisioningFailed");
        assertThat(outbox.getStatus()).isEqualTo(OutboxStatus.PENDING);

        JsonNode outboxJson = objectMapper.readTree(outbox.getPayload());
        assertThat(outboxJson.get("payload").get("tenantId").asString()).isEqualTo(tenantId.toString());
        assertThat(outboxJson.get("payload").get("provisioningRequestId").asString()).isEqualTo(requestId.toString());
        assertThat(outboxJson.get("payload").get("failureCode").asString()).isEqualTo("TENANT_SCHEMA_MIGRATION_FAILED");
    }
}
