package com.orderservice.tenancy.provisioning;

import com.orderservice.platform.entity.ProvisioningStatus;
import com.orderservice.platform.entity.TenantSchemaRegistry;
import com.orderservice.platform.repository.TenantSchemaRegistryRepository;
import com.orderservice.tenancy.context.SchemaNameDeriver;
import com.orderservice.test.OrderServiceTestContainerBase;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
class TenantProvisioningServiceTest extends OrderServiceTestContainerBase {

    @Autowired
    private TenantProvisioningService provisioningService;

    @Autowired
    private TenantSchemaRegistryRepository registryRepository;

    @Test
    void provisionNewTenant_createsSchemaAndTablesAndRegisters() throws Exception {
        UUID tenantId = UUID.randomUUID();
        String requestId = "req-" + UUID.randomUUID();

        ProvisioningResult result = provisioningService.provision(
                new ProvisioningRequest(tenantId, requestId));

        assertThat(result).isNotNull();
        assertThat(result.tenantId()).isEqualTo(tenantId);
        assertThat(result.provisioningStatus()).isEqualTo(ProvisioningStatus.READY);
        assertThat(result.schemaName()).isEqualTo(SchemaNameDeriver.derive(tenantId));
        assertThat(result.schemaVersion()).isNotNull();

        // Check registry record in database
        Optional<TenantSchemaRegistry> registry = registryRepository.findByTenantId(tenantId);
        assertThat(registry).isPresent();
        assertThat(registry.get().getProvisioningStatus()).isEqualTo(ProvisioningStatus.READY);
        assertThat(registry.get().getSchemaName()).isEqualTo(result.schemaName());

        // Verify physical database objects
        try (Connection conn = getDirectConnection();
             Statement stmt = conn.createStatement()) {

            // Schema exists
            ResultSet rs = stmt.executeQuery(
                    "SELECT 1 FROM information_schema.schemata WHERE schema_name = '" + result.schemaName() + "'");
            assertThat(rs.next()).isTrue();

            // orders table exists in tenant schema
            rs = stmt.executeQuery(
                    "SELECT 1 FROM information_schema.tables WHERE table_schema = '" + result.schemaName() +
                    "' AND table_name = 'orders'");
            assertThat(rs.next()).isTrue();

            // order_items table exists in tenant schema
            rs = stmt.executeQuery(
                    "SELECT 1 FROM information_schema.tables WHERE table_schema = '" + result.schemaName() +
                    "' AND table_name = 'order_items'");
            assertThat(rs.next()).isTrue();

            // flyway_schema_history exists in tenant schema
            rs = stmt.executeQuery(
                    "SELECT 1 FROM information_schema.tables WHERE table_schema = '" + result.schemaName() +
                    "' AND table_name = 'flyway_schema_history'");
            assertThat(rs.next()).isTrue();
        }
    }

    @Test
    void provisionSameTenant_isIdempotent() {
        UUID tenantId = UUID.randomUUID();
        String requestId = "req-" + UUID.randomUUID();

        ProvisioningResult first = provisioningService.provision(
                new ProvisioningRequest(tenantId, requestId));
        assertThat(first.provisioningStatus()).isEqualTo(ProvisioningStatus.READY);

        // Call again with same requestId
        ProvisioningResult second = provisioningService.provision(
                new ProvisioningRequest(tenantId, requestId));
        assertThat(second.provisioningStatus()).isEqualTo(ProvisioningStatus.READY);
        assertThat(second.schemaName()).isEqualTo(first.schemaName());
        assertThat(second.message()).contains("idempotent");
    }

    @Test
    void provisionSameTenant_differentRequestId_returnsReadyWithoutError() {
        UUID tenantId = UUID.randomUUID();

        ProvisioningResult first = provisioningService.provision(
                new ProvisioningRequest(tenantId, "req-1"));
        assertThat(first.provisioningStatus()).isEqualTo(ProvisioningStatus.READY);

        ProvisioningResult second = provisioningService.provision(
                new ProvisioningRequest(tenantId, "req-2"));
        assertThat(second.provisioningStatus()).isEqualTo(ProvisioningStatus.READY);
    }

    @Test
    void provisionNullTenantId_throwsException() {
        assertThatThrownBy(() -> provisioningService.provision(new ProvisioningRequest(null, "req-null")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void getStatus_existingTenant_returnsStatus() {
        UUID tenantId = UUID.randomUUID();
        provisioningService.provision(new ProvisioningRequest(tenantId, "status-req"));

        ProvisioningResult status = provisioningService.getStatus(tenantId);
        assertThat(status.tenantId()).isEqualTo(tenantId);
        assertThat(status.provisioningStatus()).isEqualTo(ProvisioningStatus.READY);
    }

    @Test
    void getStatus_unknownTenant_throwsTenantNotFound() {
        UUID unknown = UUID.randomUUID();
        assertThatThrownBy(() -> provisioningService.getStatus(unknown))
                .isInstanceOf(TenantProvisioningException.class)
                .hasMessageContaining("No provisioning record found");
    }
}
