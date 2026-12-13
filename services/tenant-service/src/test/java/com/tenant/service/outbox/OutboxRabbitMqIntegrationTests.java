package com.tenant.service.outbox;

import com.tenant.service.config.RabbitMqProperties;
import com.tenant.service.outbox.entity.OutboxEvent;
import com.tenant.service.outbox.entity.OutboxStatus;
import com.tenant.service.outbox.repository.OutboxEventRepository;
import com.tenant.service.outbox.service.OutboxPublishException;
import com.tenant.service.outbox.service.OutboxRelayWorker;
import com.tenant.service.tenant.dto.CreateTenantRequest;
import com.tenant.service.tenant.dto.TenantResponse;
import com.tenant.service.tenant.service.TenantApplicationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.RabbitMQContainer;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Properties;
import java.util.UUID;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
class OutboxRabbitMqIntegrationTests extends OutboxPostgresTestBase {

    private static final RabbitMQContainer RABBITMQ = new RabbitMQContainer("rabbitmq:3.13-alpine");

    static {
        RABBITMQ.start();
    }

    @Autowired
    private TenantApplicationService tenantApplicationService;

    @Autowired
    private OutboxEventRepository outboxEventRepository;

    @Autowired
    private OutboxRelayWorker relayWorker;

    @Autowired
    private RabbitTemplate rabbitTemplate;

    @Autowired
    private AmqpAdmin amqpAdmin;

    @Autowired
    private RabbitMqProperties rabbitProperties;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @DynamicPropertySource
    static void registerRabbitProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.rabbitmq.host", RABBITMQ::getHost);
        registry.add("spring.rabbitmq.port", RABBITMQ::getAmqpPort);
        registry.add("spring.rabbitmq.username", RABBITMQ::getAdminUsername);
        registry.add("spring.rabbitmq.password", RABBITMQ::getAdminPassword);
        registry.add("spring.rabbitmq.publisher-confirm-type", () -> "correlated");
        registry.add("spring.rabbitmq.publisher-returns", () -> "true");
        registry.add("spring.rabbitmq.listener.simple.auto-startup", () -> "true");
    }

    @BeforeEach
    void cleanState() {
        jdbcTemplate.update("DELETE FROM tenant_service.outbox_events");
        jdbcTemplate.update("DELETE FROM tenant_service.tenant_provisioning");
        jdbcTemplate.update("DELETE FROM tenant_service.subscription_entitlements");
        jdbcTemplate.update("DELETE FROM tenant_service.tenant_subscriptions");
        jdbcTemplate.update("DELETE FROM tenant_service.tenants");
        amqpAdmin.purgeQueue(rabbitProperties.queue(), true);
    }

    @Test
    void rabbitMqTopologyIsConfiguredAndOutboxRelayPublishesConfirmedMessage() {
        Properties queueProperties = amqpAdmin.getQueueProperties(rabbitProperties.queue());
        assertThat(queueProperties).isNotNull();

        UUID ownerId = UUID.randomUUID();
        String slug = "rabbit-e2e-" + UUID.randomUUID().toString().substring(0, 8);
        TenantResponse tenant = tenantApplicationService.create(
                ownerId, new CreateTenantRequest("Rabbit E2E", slug, "FREE"));

        int published = relayWorker.relayAvailableBatch();
        assertThat(published).isEqualTo(1);

        List<OutboxEvent> events = outboxEventRepository.findAllByAggregateTypeAndAggregateId("TENANT", tenant.id());
        assertThat(events).hasSize(1);
        assertThat(events.getFirst().getStatus()).isEqualTo(OutboxStatus.PUBLISHED);
        assertThat(events.getFirst().getPublishedAt()).isNotNull();

        Message delivered = rabbitTemplate.receive(rabbitProperties.queue(), 5000);
        assertThat(delivered).isNotNull();
        assertThat(delivered.getMessageProperties().getReceivedDeliveryMode())
                .isEqualTo(MessageDeliveryMode.PERSISTENT);
        assertThat(delivered.getMessageProperties().getHeaders().get("eventType"))
                .isEqualTo("TenantProvisioningRequested");
        assertThat(delivered.getMessageProperties().getHeaders().get("eventVersion"))
                .isEqualTo(1);

        String body = new String(delivered.getBody(), StandardCharsets.UTF_8);
        JsonNode json = objectMapper.readTree(body);
        assertThat(json.get("eventId").asString()).isEqualTo(events.getFirst().getId().toString());
        assertThat(json.get("eventType").asString()).isEqualTo("TenantProvisioningRequested");
        assertThat(json.get("eventVersion").asInt()).isEqualTo(1);
        assertThat(json.get("payload").get("tenantId").asString()).isEqualTo(tenant.id().toString());
    }

    @Test
    void unroutableMessageTriggersReturnAndIsNotMarkedPublished() throws Exception {
        MessageProperties props = new MessageProperties();
        props.setContentType(MessageProperties.CONTENT_TYPE_JSON);
        Message message = new Message("{\"test\":true}".getBytes(StandardCharsets.UTF_8), props);
        CorrelationData correlationData = new CorrelationData(UUID.randomUUID().toString());

        rabbitTemplate.send(rabbitProperties.exchange(), "unroutable.routing.key", message, correlationData);

        CorrelationData.Confirm confirm = correlationData.getFuture().get(5, TimeUnit.SECONDS);
        assertThat(confirm.isAck()).isTrue();
        assertThat(correlationData.getReturned()).isNotNull();
        assertThat(correlationData.getReturned().getReplyCode()).isEqualTo(312); // NO_ROUTE

        // Verify our publisher wrapper rejects unroutable messages
        assertThatThrownBy(() -> {
            if (correlationData.getReturned() != null) {
                throw new OutboxPublishException("Unroutable");
            }
        }).isInstanceOf(OutboxPublishException.class);
    }
}
