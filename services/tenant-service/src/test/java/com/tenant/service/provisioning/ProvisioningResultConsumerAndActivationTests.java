package com.tenant.service.provisioning;

import com.tenant.service.config.RabbitMqProperties;
import com.tenant.service.outbox.OutboxPostgresTestBase;
import com.tenant.service.outbox.entity.OutboxEvent;
import com.tenant.service.outbox.repository.OutboxEventRepository;
import com.tenant.service.provisioning.entity.ProvisioningStatus;
import com.tenant.service.provisioning.entity.TenantProvisioning;
import com.tenant.service.provisioning.repository.ProcessedEventRepository;
import com.tenant.service.provisioning.repository.TenantProvisioningRepository;
import com.tenant.service.subscription.entity.TenantSubscription;
import com.tenant.service.subscription.entity.TenantSubscriptionStatus;
import com.tenant.service.subscription.repository.TenantSubscriptionRepository;
import com.tenant.service.subscription.service.SubscriptionActivationService;
import com.tenant.service.tenant.dto.CreateTenantRequest;
import com.tenant.service.tenant.dto.TenantResponse;
import com.tenant.service.tenant.service.TenantApplicationService;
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
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.RabbitMQContainer;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.function.BooleanSupplier;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
class ProvisioningResultConsumerAndActivationTests extends OutboxPostgresTestBase {

    private static final RabbitMQContainer RABBITMQ = new RabbitMQContainer("rabbitmq:3.13-alpine");

    static {
        RABBITMQ.start();
    }

    @Autowired
    private TenantApplicationService tenantApplicationService;

    @Autowired
    private SubscriptionActivationService subscriptionActivationService;

    @Autowired
    private TenantProvisioningRepository tenantProvisioningRepository;

    @Autowired
    private TenantSubscriptionRepository subscriptionRepository;

    @Autowired
    private ProcessedEventRepository processedEventRepository;

    @Autowired
    private OutboxEventRepository outboxEventRepository;

    @Autowired
    private RabbitTemplate rabbitTemplate;

    @Autowired
    private AmqpAdmin amqpAdmin;

    @Autowired
    private RabbitMqProperties rabbitProperties;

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
        registry.add("spring.rabbitmq.dynamic", () -> "true");
    }

    @BeforeEach
    void cleanState() {
        jdbcTemplate.update("DELETE FROM tenant_service.processed_events");
        jdbcTemplate.update("DELETE FROM tenant_service.outbox_events");
        jdbcTemplate.update("DELETE FROM tenant_service.tenant_provisioning");
        jdbcTemplate.update("DELETE FROM tenant_service.subscription_entitlements");
        jdbcTemplate.update("DELETE FROM tenant_service.tenant_subscriptions");
        jdbcTemplate.update("DELETE FROM tenant_service.tenants");
        amqpAdmin.purgeQueue(rabbitProperties.resultQueue(), true);
        amqpAdmin.purgeQueue(rabbitProperties.resultDlq(), true);
    }

    @Test
    void completionEventTransitionsProvisioningToReadyAndHandlesDuplicatesIdempotently() throws Exception {
        TenantResponse tenant = tenantApplicationService.create(
                UUID.randomUUID(),
                new CreateTenantRequest("Result Ready", "ready-" + shortId(), "FREE"));
        TenantProvisioning provisioning = tenantProvisioningRepository.findByTenantId(tenant.id()).orElseThrow();

        UUID eventId = UUID.randomUUID();
        sendResult(rabbitProperties.resultCompletedRoutingKey(), """
                {
                  "eventId": "%s",
                  "eventType": "TenantProvisioningCompleted",
                  "eventVersion": 1,
                  "occurredAt": "2026-12-04T08:05:00Z",
                  "payload": {
                    "tenantId": "%s",
                    "provisioningRequestId": "%s",
                    "status": "READY"
                  }
                }
                """.formatted(eventId, tenant.id(), provisioning.getId()));

        awaitUntil(() -> processedEventRepository.existsById(eventId), Duration.ofSeconds(10));

        TenantProvisioning updated = tenantProvisioningRepository.findByTenantId(tenant.id()).orElseThrow();
        assertThat(updated.getStatus()).isEqualTo(ProvisioningStatus.READY);
        assertThat(updated.getCompletedAt()).isNotNull();
        assertThat(updated.getLastError()).isNull();

        // Duplicate delivery of same eventId and stale failure with different eventId must not overwrite READY
        sendResult(rabbitProperties.resultCompletedRoutingKey(), """
                {
                  "eventId": "%s",
                  "eventType": "TenantProvisioningCompleted",
                  "eventVersion": 1,
                  "occurredAt": "2026-12-04T08:05:01Z",
                  "payload": {
                    "tenantId": "%s",
                    "provisioningRequestId": "%s",
                    "status": "READY"
                  }
                }
                """.formatted(eventId, tenant.id(), provisioning.getId()));

        UUID staleFailureEventId = UUID.randomUUID();
        sendResult(rabbitProperties.resultFailedRoutingKey(), """
                {
                  "eventId": "%s",
                  "eventType": "TenantProvisioningFailed",
                  "eventVersion": 1,
                  "occurredAt": "2026-12-04T08:05:02Z",
                  "payload": {
                    "tenantId": "%s",
                    "provisioningRequestId": "%s",
                    "status": "FAILED",
                    "failureCode": "STALE_FAILURE",
                    "failureMessage": "Stale failure should be ignored"
                  }
                }
                """.formatted(staleFailureEventId, tenant.id(), provisioning.getId()));

        awaitUntil(() -> processedEventRepository.existsById(staleFailureEventId), Duration.ofSeconds(10));

        TenantProvisioning stillReady = tenantProvisioningRepository.findByTenantId(tenant.id()).orElseThrow();
        assertThat(stillReady.getStatus()).isEqualTo(ProvisioningStatus.READY);
        assertThat(stillReady.getLastError()).isNull();
    }

    @Test
    void failureEventMarksProvisioningFailedAndPreservesDiagnostics() throws Exception {
        TenantResponse tenant = tenantApplicationService.create(
                UUID.randomUUID(),
                new CreateTenantRequest("Result Fail", "fail-" + shortId(), "FREE"));
        TenantProvisioning provisioning = tenantProvisioningRepository.findByTenantId(tenant.id()).orElseThrow();

        UUID failureEventId = UUID.randomUUID();
        sendResult(rabbitProperties.resultFailedRoutingKey(), """
                {
                  "eventId": "%s",
                  "eventType": "TenantProvisioningFailed",
                  "eventVersion": 1,
                  "occurredAt": "2026-12-04T08:05:00Z",
                  "payload": {
                    "tenantId": "%s",
                    "provisioningRequestId": "%s",
                    "status": "FAILED",
                    "failureCode": "TENANT_SCHEMA_MIGRATION_FAILED",
                    "failureMessage": "Tenant schema migration failed."
                  }
                }
                """.formatted(failureEventId, tenant.id(), provisioning.getId()));

        awaitUntil(() -> processedEventRepository.existsById(failureEventId), Duration.ofSeconds(10));

        TenantProvisioning failed = tenantProvisioningRepository.findByTenantId(tenant.id()).orElseThrow();
        assertThat(failed.getStatus()).isEqualTo(ProvisioningStatus.FAILED);
        assertThat(failed.getFailureCode()).isEqualTo("TENANT_SCHEMA_MIGRATION_FAILED");
        assertThat(failed.getLastError()).isEqualTo("Tenant schema migration failed.");
    }

    @Test
    void mismatchedRequestIdRoutesResultMessageToDeadLetterQueue() throws Exception {
        TenantResponse tenant = tenantApplicationService.create(
                UUID.randomUUID(),
                new CreateTenantRequest("Mismatch DLQ", "dlq-" + shortId(), "FREE"));

        sendResult(rabbitProperties.resultCompletedRoutingKey(), """
                {
                  "eventId": "%s",
                  "eventType": "TenantProvisioningCompleted",
                  "eventVersion": 1,
                  "occurredAt": "2026-12-04T08:05:00Z",
                  "payload": {
                    "tenantId": "%s",
                    "provisioningRequestId": "%s",
                    "status": "READY"
                  }
                }
                """.formatted(UUID.randomUUID(), tenant.id(), UUID.randomUUID()));

        Message dlqMessage = rabbitTemplate.receive(rabbitProperties.resultDlq(), 5000);
        assertThat(dlqMessage).isNotNull();

        TenantProvisioning stillPending = tenantProvisioningRepository.findByTenantId(tenant.id()).orElseThrow();
        assertThat(stillPending.getStatus()).isEqualTo(ProvisioningStatus.PENDING);
    }

    @Test
    void paidSubscriptionActivationAtomicallyActivatesSubscriptionCreatesProvisioningAndOutbox() {
        TenantResponse paidTenant = tenantApplicationService.create(
                UUID.randomUUID(),
                new CreateTenantRequest("Paid Tenant", "paid-" + shortId(), "STARTER"));

        assertThat(paidTenant.subscription().status()).isEqualTo(TenantSubscriptionStatus.PENDING_PAYMENT);
        assertThat(tenantProvisioningRepository.findByTenantId(paidTenant.id())).isEmpty();
        assertThat(outboxEventRepository.findAllByAggregateTypeAndAggregateId("TENANT", paidTenant.id())).isEmpty();

        subscriptionActivationService.activateAfterPaymentConfirmation(paidTenant.id(), "pay-ref-123");
        // Idempotent repeat call must not emit a second outbox event
        subscriptionActivationService.activateAfterPaymentConfirmation(paidTenant.id(), "pay-ref-123");

        TenantSubscription activeSub = subscriptionRepository.findByTenantId(paidTenant.id()).orElseThrow();
        assertThat(activeSub.getStatus()).isEqualTo(TenantSubscriptionStatus.ACTIVE);
        assertThat(activeSub.getStartedAt()).isNotNull();

        TenantProvisioning provisioning = tenantProvisioningRepository.findByTenantId(paidTenant.id()).orElseThrow();
        assertThat(provisioning.getStatus()).isEqualTo(ProvisioningStatus.PENDING);

        List<OutboxEvent> events = outboxEventRepository.findAllByAggregateTypeAndAggregateId("TENANT", paidTenant.id());
        assertThat(events).hasSize(1);
        assertThat(events.getFirst().getEventType()).isEqualTo("TenantProvisioningRequested");
    }

    private void sendResult(String routingKey, String body) {
        MessageProperties props = new MessageProperties();
        props.setContentType(MessageProperties.CONTENT_TYPE_JSON);
        props.setContentEncoding(StandardCharsets.UTF_8.name());
        props.setDeliveryMode(MessageDeliveryMode.PERSISTENT);
        rabbitTemplate.send(
                rabbitProperties.resultExchange(),
                routingKey,
                new Message(body.getBytes(StandardCharsets.UTF_8), props));
    }

    private static String shortId() {
        return UUID.randomUUID().toString().substring(0, 8);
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
