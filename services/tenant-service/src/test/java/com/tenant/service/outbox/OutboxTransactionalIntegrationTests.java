package com.tenant.service.outbox;

import com.tenant.service.common.exception.DuplicateTenantSlugException;
import com.tenant.service.outbox.entity.OutboxEvent;
import com.tenant.service.outbox.entity.OutboxStatus;
import com.tenant.service.outbox.repository.OutboxEventRepository;
import com.tenant.service.provisioning.entity.ProvisioningStatus;
import com.tenant.service.provisioning.entity.TenantProvisioning;
import com.tenant.service.provisioning.repository.TenantProvisioningRepository;
import com.tenant.service.subscription.entity.TenantSubscriptionStatus;
import com.tenant.service.tenant.dto.CreateTenantRequest;
import com.tenant.service.tenant.dto.TenantResponse;
import com.tenant.service.tenant.service.TenantApplicationService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
class OutboxTransactionalIntegrationTests extends OutboxPostgresTestBase {

    @Autowired
    private TenantApplicationService tenantApplicationService;

    @Autowired
    private TenantProvisioningRepository tenantProvisioningRepository;

    @Autowired
    private OutboxEventRepository outboxEventRepository;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @DynamicPropertySource
    static void disableRabbitDynamic(DynamicPropertyRegistry registry) {
        registry.add("spring.rabbitmq.dynamic", () -> "false");
    }

    @BeforeEach
    void cleanDatabase() {
        jdbcTemplate.execute("DROP TRIGGER IF EXISTS test_fail_outbox ON tenant_service.outbox_events");
        jdbcTemplate.execute("DROP FUNCTION IF EXISTS tenant_service.test_fail_outbox()");
        jdbcTemplate.execute("DROP TRIGGER IF EXISTS test_fail_provisioning ON tenant_service.tenant_provisioning");
        jdbcTemplate.execute("DROP FUNCTION IF EXISTS tenant_service.test_fail_provisioning()");
        jdbcTemplate.update("DELETE FROM tenant_service.outbox_events");
        jdbcTemplate.update("DELETE FROM tenant_service.tenant_provisioning");
        jdbcTemplate.update("DELETE FROM tenant_service.subscription_entitlements");
        jdbcTemplate.update("DELETE FROM tenant_service.tenant_subscriptions");
        jdbcTemplate.update("DELETE FROM tenant_service.tenants");
    }

    @Test
    void freeTenantCreationPersistsAllEntitiesAndExactlyOneOutboxEvent() {
        UUID ownerId = UUID.randomUUID();
        String slug = "acme-free-" + UUID.randomUUID().toString().substring(0, 8);

        TenantResponse response = tenantApplicationService.create(
                ownerId, new CreateTenantRequest("Acme Free", slug, "FREE"));

        assertThat(response.subscription().status()).isEqualTo(TenantSubscriptionStatus.ACTIVE);

        TenantProvisioning provisioning = tenantProvisioningRepository.findByTenantId(response.id()).orElseThrow();
        assertThat(provisioning.getStatus()).isEqualTo(ProvisioningStatus.PENDING);

        List<OutboxEvent> events = outboxEventRepository.findAllByAggregateTypeAndAggregateId("TENANT", response.id());
        assertThat(events).hasSize(1);

        OutboxEvent outboxEvent = events.getFirst();
        assertThat(outboxEvent.getEventType()).isEqualTo("TenantProvisioningRequested");
        assertThat(outboxEvent.getEventVersion()).isEqualTo(1);
        assertThat(outboxEvent.getStatus()).isEqualTo(OutboxStatus.PENDING);
        assertThat(outboxEvent.getAttemptCount()).isEqualTo(0);
        assertThat(outboxEvent.getPayload()).contains(response.id().toString());
        assertThat(outboxEvent.getPayload()).contains(provisioning.getId().toString());
    }

    @Test
    void pendingPaymentTenantDoesNotEmitProvisioningOutboxEventOnCreation() {
        UUID ownerId = UUID.randomUUID();
        String slug = "acme-paid-" + UUID.randomUUID().toString().substring(0, 8);

        TenantResponse response = tenantApplicationService.create(
                ownerId, new CreateTenantRequest("Acme Paid", slug, "STARTER"));

        assertThat(response.subscription().status()).isEqualTo(TenantSubscriptionStatus.PENDING_PAYMENT);
        assertThat(tenantProvisioningRepository.findByTenantId(response.id())).isEmpty();
        assertThat(outboxEventRepository.findAllByAggregateTypeAndAggregateId("TENANT", response.id())).isEmpty();
    }

    @Test
    void outboxPersistenceFailureRollsBackEntireTenantCreationTransaction() {
        jdbcTemplate.execute("""
                CREATE FUNCTION tenant_service.test_fail_outbox() RETURNS TRIGGER AS $$
                BEGIN
                    RAISE EXCEPTION 'simulated outbox write failure';
                END;
                $$ LANGUAGE plpgsql;
                """);
        jdbcTemplate.execute("""
                CREATE TRIGGER test_fail_outbox
                    BEFORE INSERT ON tenant_service.outbox_events
                    FOR EACH ROW EXECUTE FUNCTION tenant_service.test_fail_outbox();
                """);

        UUID ownerId = UUID.randomUUID();
        String slug = "rollback-outbox-" + UUID.randomUUID().toString().substring(0, 8);

        assertThatThrownBy(() -> tenantApplicationService.create(
                ownerId, new CreateTenantRequest("Rollback Outbox", slug, "FREE")))
                .isInstanceOf(RuntimeException.class);

        assertThat(count("tenant_service.tenants")).isZero();
        assertThat(count("tenant_service.tenant_memberships")).isZero();
        assertThat(count("tenant_service.tenant_subscriptions")).isZero();
        assertThat(count("tenant_service.subscription_entitlements")).isZero();
        assertThat(count("tenant_service.tenant_provisioning")).isZero();
        assertThat(count("tenant_service.outbox_events")).isZero();
    }

    @Test
    void provisioningPersistenceFailureRollsBackEntireTenantCreationTransaction() {
        jdbcTemplate.execute("""
                CREATE FUNCTION tenant_service.test_fail_provisioning() RETURNS TRIGGER AS $$
                BEGIN
                    RAISE EXCEPTION 'simulated provisioning write failure';
                END;
                $$ LANGUAGE plpgsql;
                """);
        jdbcTemplate.execute("""
                CREATE TRIGGER test_fail_provisioning
                    BEFORE INSERT ON tenant_service.tenant_provisioning
                    FOR EACH ROW EXECUTE FUNCTION tenant_service.test_fail_provisioning();
                """);

        UUID ownerId = UUID.randomUUID();
        String slug = "rollback-prov-" + UUID.randomUUID().toString().substring(0, 8);

        assertThatThrownBy(() -> tenantApplicationService.create(
                ownerId, new CreateTenantRequest("Rollback Prov", slug, "FREE")))
                .isInstanceOf(RuntimeException.class);

        assertThat(count("tenant_service.tenants")).isZero();
        assertThat(count("tenant_service.tenant_memberships")).isZero();
        assertThat(count("tenant_service.tenant_subscriptions")).isZero();
        assertThat(count("tenant_service.subscription_entitlements")).isZero();
        assertThat(count("tenant_service.tenant_provisioning")).isZero();
        assertThat(count("tenant_service.outbox_events")).isZero();
    }

    @Test
    void duplicateSlugThrowsConflictWithoutCreatingSecondOutboxEvent() {
        UUID ownerId = UUID.randomUUID();
        String slug = "dup-slug-" + UUID.randomUUID().toString().substring(0, 8);

        tenantApplicationService.create(ownerId, new CreateTenantRequest("First", slug, "FREE"));

        assertThatThrownBy(() -> tenantApplicationService.create(
                ownerId, new CreateTenantRequest("Second", slug, "FREE")))
                .isInstanceOf(DuplicateTenantSlugException.class);

        assertThat(count("tenant_service.tenants")).isEqualTo(1);
        assertThat(count("tenant_service.outbox_events")).isEqualTo(1);
    }

    private int count(String table) {
        Integer result = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + table, Integer.class);
        return result == null ? 0 : result;
    }
}
