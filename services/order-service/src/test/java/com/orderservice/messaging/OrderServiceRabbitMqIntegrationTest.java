package com.orderservice.messaging;

import com.orderservice.messaging.config.OrderProvisioningProperties;
import com.orderservice.messaging.outbox.OrderOutboxRelayWorker;
import com.orderservice.platform.entity.OutboxEvent;
import com.orderservice.platform.entity.OutboxStatus;
import com.orderservice.platform.entity.ProcessedEvent;
import com.orderservice.platform.entity.ProvisioningStatus;
import com.orderservice.platform.entity.TenantSchemaRegistry;
import com.orderservice.platform.repository.OutboxEventRepository;
import com.orderservice.platform.repository.ProcessedEventRepository;
import com.orderservice.platform.repository.TenantSchemaRegistryRepository;
import com.orderservice.tenancy.context.SchemaNameDeriver;
import com.orderservice.test.OrderServiceRabbitMqTestBase;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
class OrderServiceRabbitMqIntegrationTest extends OrderServiceRabbitMqTestBase {

    @Autowired
    private RabbitTemplate rabbitTemplate;

    @Autowired
    private AmqpAdmin amqpAdmin;

    @Autowired
    private OrderProvisioningProperties provisioningProperties;

    @Autowired
    private TenantSchemaRegistryRepository registryRepository;

    @Autowired
    private ProcessedEventRepository processedEventRepository;

    @Autowired
    private OutboxEventRepository outboxEventRepository;

    @Autowired
    private OrderOutboxRelayWorker outboxRelayWorker;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ObjectMapper objectMapper;

    @BeforeEach
    void purgeQueues() {
        jdbcTemplate.update("DELETE FROM order_service.outbox_events");
        jdbcTemplate.update("DELETE FROM order_service.processed_events");
        amqpAdmin.purgeQueue(provisioningProperties.rabbitmq().requestQueue(), true);
        amqpAdmin.purgeQueue(provisioningProperties.rabbitmq().requestDlq(), true);
        amqpAdmin.purgeQueue(provisioningProperties.rabbitmq().resultQueue(), true);
        amqpAdmin.purgeQueue(provisioningProperties.rabbitmq().resultDlq(), true);
    }

    @Test
    void validEventProvisionsIsolatedTenantSchemaRunsFlywayAndProducesCompletedOutboxEvent() throws Exception {
        UUID eventId1 = UUID.randomUUID();
        UUID tenantId1 = UUID.randomUUID();
        UUID requestId1 = UUID.randomUUID();

        publishRequestEvent(eventId1, tenantId1, requestId1, 1);

        awaitUntil(() -> registryRepository.findByTenantId(tenantId1)
                .map(r -> r.getProvisioningStatus() == ProvisioningStatus.READY)
                .orElse(false), Duration.ofSeconds(10));

        String schema1 = SchemaNameDeriver.derive(tenantId1);
        assertTenantTablesExist(schema1);

        TenantSchemaRegistry reg1 = registryRepository.findByTenantId(tenantId1).orElseThrow();
        assertThat(reg1.getSchemaName()).isEqualTo(schema1);
        assertThat(reg1.getSchemaVersion()).isEqualTo("2");
        assertThat(reg1.getStartedAt()).isNotNull();
        assertThat(reg1.getCompletedAt()).isNotNull();
        assertThat(reg1.getLastEventId()).isEqualTo(eventId1);

        ProcessedEvent processed = processedEventRepository.findById(eventId1).orElseThrow();
        assertThat(processed.getOutcome()).isEqualTo("READY");
        assertThat(processed.getTenantId()).isEqualTo(tenantId1);

        List<OutboxEvent> outboxEvents = outboxEventRepository
                .findAllByAggregateTypeAndAggregateIdOrderByCreatedAtAsc("TENANT", tenantId1);
        assertThat(outboxEvents).hasSize(1);
        OutboxEvent outbox = outboxEvents.getFirst();
        assertThat(outbox.getEventType()).isEqualTo("TenantProvisioningCompleted");
        assertThat(outbox.getStatus()).isEqualTo(OutboxStatus.PENDING);

        // Relay completion event to RabbitMQ result queue and verify wire contract
        int published = outboxRelayWorker.relayAvailableBatch();
        assertThat(published).isGreaterThanOrEqualTo(1);

        OutboxEvent publishedOutbox = outboxEventRepository.findById(outbox.getId()).orElseThrow();
        assertThat(publishedOutbox.getStatus()).isEqualTo(OutboxStatus.PUBLISHED);

        Message resultMsg = rabbitTemplate.receive(provisioningProperties.rabbitmq().resultQueue(), 5000);
        assertThat(resultMsg).isNotNull();
        assertThat(resultMsg.getMessageProperties().getReceivedDeliveryMode())
                .isEqualTo(MessageDeliveryMode.PERSISTENT);
        assertThat(resultMsg.getMessageProperties().getHeaders().get("eventType"))
                .isEqualTo("TenantProvisioningCompleted");

        JsonNode json = objectMapper.readTree(new String(resultMsg.getBody(), StandardCharsets.UTF_8));
        assertThat(json.get("eventType").asString()).isEqualTo("TenantProvisioningCompleted");
        assertThat(json.get("eventVersion").asInt()).isEqualTo(1);
        assertThat(json.get("payload").get("tenantId").asString()).isEqualTo(tenantId1.toString());
        assertThat(json.get("payload").get("provisioningRequestId").asString()).isEqualTo(requestId1.toString());
        assertThat(json.get("payload").get("status").asString()).isEqualTo("READY");

        // Second tenant receives a completely separate schema
        UUID tenantId2 = UUID.randomUUID();
        publishRequestEvent(UUID.randomUUID(), tenantId2, UUID.randomUUID(), 1);
        awaitUntil(() -> registryRepository.findByTenantId(tenantId2)
                .map(r -> r.getProvisioningStatus() == ProvisioningStatus.READY)
                .orElse(false), Duration.ofSeconds(10));

        String schema2 = SchemaNameDeriver.derive(tenantId2);
        assertThat(schema2).isNotEqualTo(schema1);
        assertTenantTablesExist(schema2);
    }

    @Test
    void duplicateDeliveryDoesNotDuplicateProvisioningOrCorruptReadyTenant() throws Exception {
        UUID eventId = UUID.randomUUID();
        UUID tenantId = UUID.randomUUID();
        UUID requestId = UUID.randomUUID();

        publishRequestEvent(eventId, tenantId, requestId, 1);

        awaitUntil(() -> processedEventRepository.existsById(eventId), Duration.ofSeconds(10));
        awaitUntil(() -> registryRepository.findByTenantId(tenantId)
                .map(r -> r.getProvisioningStatus() == ProvisioningStatus.READY)
                .orElse(false), Duration.ofSeconds(10));

        // Redeliver exact duplicate eventId + also deliver a second eventId for same requestId
        publishRequestEvent(eventId, tenantId, requestId, 1);
        UUID secondEventId = UUID.randomUUID();
        publishRequestEvent(secondEventId, tenantId, requestId, 1);

        awaitUntil(() -> processedEventRepository.existsById(secondEventId), Duration.ofSeconds(10));

        TenantSchemaRegistry registry = registryRepository.findByTenantId(tenantId).orElseThrow();
        assertThat(registry.getProvisioningStatus()).isEqualTo(ProvisioningStatus.READY);

        List<OutboxEvent> outboxEvents = outboxEventRepository
                .findAllByAggregateTypeAndAggregateIdOrderByCreatedAtAsc("TENANT", tenantId);
        assertThat(outboxEvents).hasSize(1);
    }

    @Test
    void concurrentRabbitMessagesForSameTenantAreHandledSafely() throws Exception {
        UUID tenantId = UUID.randomUUID();
        int messageCount = 5;
        ExecutorService executor = Executors.newFixedThreadPool(messageCount);
        CountDownLatch start = new CountDownLatch(1);
        List<UUID> eventIds = new ArrayList<>();

        for (int i = 0; i < messageCount; i++) {
            UUID eventId = UUID.randomUUID();
            eventIds.add(eventId);
            UUID reqId = UUID.randomUUID();
            executor.submit(() -> {
                try {
                    start.await();
                    publishRequestEvent(eventId, tenantId, reqId, 1);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
        }

        start.countDown();
        executor.shutdown();
        assertThat(executor.awaitTermination(10, TimeUnit.SECONDS)).isTrue();

        awaitUntil(() -> registryRepository.findByTenantId(tenantId)
                .map(r -> r.getProvisioningStatus() == ProvisioningStatus.READY)
                .orElse(false), Duration.ofSeconds(15));

        TenantSchemaRegistry registry = registryRepository.findByTenantId(tenantId).orElseThrow();
        assertThat(registry.getProvisioningStatus()).isEqualTo(ProvisioningStatus.READY);
        assertTenantTablesExist(registry.getSchemaName());
    }

    @Test
    void recoveryFromFailedAndStaleProvisioningWithPartialSchemaSucceeds() throws Exception {
        UUID tenantId = UUID.randomUUID();
        String schemaName = SchemaNameDeriver.derive(tenantId);

        // Simulate process crash after schema creation by migrator but before Flyway/READY (stale PROVISIONING lease)
        try (Connection conn = DriverManager.getConnection(
                postgres.getJdbcUrl(), "order_service_migrator", "order-migrator-test-password");
             Statement stmt = conn.createStatement()) {
            stmt.execute("CREATE SCHEMA IF NOT EXISTS \"" + schemaName + "\"");
        }

        OffsetDateTime staleTime = OffsetDateTime.now(ZoneOffset.UTC).minusMinutes(15);
        registryRepository.saveAndFlush(TenantSchemaRegistry.builder()
                .tenantId(tenantId)
                .schemaName(schemaName)
                .provisioningStatus(ProvisioningStatus.PROVISIONING)
                .provisioningRequestId(UUID.randomUUID().toString())
                .startedAt(staleTime)
                .createdAt(staleTime)
                .updatedAt(staleTime)
                .build());

        // Force updated_at back into the past via JDBC in case Hibernate touched it
        jdbcTemplate.update(
                "UPDATE order_service.tenant_schema_registry SET updated_at = ? WHERE tenant_id = ?",
                staleTime, tenantId);

        UUID recoveryEventId = UUID.randomUUID();
        UUID recoveryRequestId = UUID.randomUUID();
        publishRequestEvent(recoveryEventId, tenantId, recoveryRequestId, 1);

        awaitUntil(() -> registryRepository.findByTenantId(tenantId)
                .map(r -> r.getProvisioningStatus() == ProvisioningStatus.READY)
                .orElse(false), Duration.ofSeconds(10));

        assertTenantTablesExist(schemaName);
        TenantSchemaRegistry recovered = registryRepository.findByTenantId(tenantId).orElseThrow();
        assertThat(recovered.getProvisioningStatus()).isEqualTo(ProvisioningStatus.READY);
        assertThat(recovered.getProvisioningRequestId()).isEqualTo(recoveryRequestId.toString());
    }

    @Test
    void invalidAndUnsupportedVersionMessagesAreRoutedToDeadLetterQueue() throws Exception {
        // 1. Malformed JSON
        sendRawRequest("{not-valid-json");

        // 2. Unsupported event version
        String unsupportedVersion = """
                {
                  "eventId": "%s",
                  "eventType": "TenantProvisioningRequested",
                  "eventVersion": 99,
                  "occurredAt": "2026-12-04T08:00:00Z",
                  "payload": {
                    "tenantId": "%s",
                    "provisioningRequestId": "%s"
                  }
                }
                """.formatted(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());
        sendRawRequest(unsupportedVersion);

        // 3. Invalid tenant UUID
        String invalidUuid = """
                {
                  "eventId": "%s",
                  "eventType": "TenantProvisioningRequested",
                  "eventVersion": 1,
                  "occurredAt": "2026-12-04T08:00:00Z",
                  "payload": {
                    "tenantId": "bad-uuid",
                    "provisioningRequestId": "%s"
                  }
                }
                """.formatted(UUID.randomUUID(), UUID.randomUUID());
        sendRawRequest(invalidUuid);

        List<Message> dlqMessages = new ArrayList<>();
        awaitUntil(() -> {
            Message m = rabbitTemplate.receive(provisioningProperties.rabbitmq().requestDlq(), 500);
            if (m != null) {
                dlqMessages.add(m);
            }
            return dlqMessages.size() >= 3;
        }, Duration.ofSeconds(10));

        assertThat(dlqMessages).hasSize(3);
        for (Message dlqMessage : dlqMessages) {
            assertThat(dlqMessage.getMessageProperties().getHeaders().get("x-dlq-error-code")).isNotNull();
        }
    }

    private void publishRequestEvent(UUID eventId, UUID tenantId, UUID requestId, int version) {
        String json = """
                {
                  "eventId": "%s",
                  "eventType": "TenantProvisioningRequested",
                  "eventVersion": %d,
                  "occurredAt": "2026-12-04T08:00:00Z",
                  "payload": {
                    "tenantId": "%s",
                    "provisioningRequestId": "%s"
                  }
                }
                """.formatted(eventId, version, tenantId, requestId);
        sendRawRequest(json);
    }

    private void sendRawRequest(String body) {
        MessageProperties props = new MessageProperties();
        props.setContentType(MessageProperties.CONTENT_TYPE_JSON);
        props.setContentEncoding(StandardCharsets.UTF_8.name());
        props.setDeliveryMode(MessageDeliveryMode.PERSISTENT);
        rabbitTemplate.send(
                provisioningProperties.rabbitmq().requestExchange(),
                provisioningProperties.rabbitmq().requestRoutingKey(),
                new Message(body.getBytes(StandardCharsets.UTF_8), props));
    }

    private void assertTenantTablesExist(String schemaName) throws Exception {
        try (Connection conn = getDirectConnection();
             Statement stmt = conn.createStatement()) {
            for (String table : List.of("orders", "order_items", "flyway_schema_history")) {
                ResultSet rs = stmt.executeQuery(
                        "SELECT 1 FROM information_schema.tables WHERE table_schema = '"
                                + schemaName + "' AND table_name = '" + table + "'");
                assertThat(rs.next()).as("Expected table %s.%s", schemaName, table).isTrue();
            }
        }
    }

    private static void awaitUntil(BooleanSupplier condition, Duration timeout) throws InterruptedException {
        long deadline = System.currentTimeMillis() + timeout.toMillis();
        while (System.currentTimeMillis() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(50);
        }
        assertThat(condition.getAsBoolean()).isTrue();
    }
}
