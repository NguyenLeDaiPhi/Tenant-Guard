package com.orderservice.tenancy.migration;

import com.orderservice.tenancy.context.SchemaNameDeriver;
import com.orderservice.tenancy.provisioning.ProvisioningRequest;
import com.orderservice.tenancy.provisioning.TenantProvisioningService;
import com.orderservice.test.OrderServiceTestContainerBase;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.Statement;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
class TenantMigrationIsolationTest extends OrderServiceTestContainerBase {

    @Autowired
    private TenantProvisioningService provisioningService;

    @Test
    void testPlatformAndTenantMigrationSeparation() throws Exception {
        UUID t1 = UUID.randomUUID();
        UUID t2 = UUID.randomUUID();

        provisioningService.provision(new ProvisioningRequest(t1, "t1-mig"));
        provisioningService.provision(new ProvisioningRequest(t2, "t2-mig"));

        String schema1 = SchemaNameDeriver.derive(t1);
        String schema2 = SchemaNameDeriver.derive(t2);

        try (Connection conn = getDirectConnection();
             Statement stmt = conn.createStatement()) {

            // Check platform schema tables
            ResultSet rs = stmt.executeQuery(
                    "SELECT table_name FROM information_schema.tables WHERE table_schema = 'order_service'");
            Set<String> platformTables = new HashSet<>();
            while (rs.next()) {
                platformTables.add(rs.getString(1));
            }
            assertThat(platformTables).contains("tenant_schema_registry", "order_service_flyway_schema_history");
            assertThat(platformTables).doesNotContain("orders", "order_items");

            // Check tenant schema tables
            rs = stmt.executeQuery(
                    "SELECT table_name FROM information_schema.tables WHERE table_schema = '" + schema1 + "'");
            Set<String> tenantTables = new HashSet<>();
            while (rs.next()) {
                tenantTables.add(rs.getString(1));
            }
            assertThat(tenantTables).contains("orders", "order_items", "flyway_schema_history");
            assertThat(tenantTables).doesNotContain("tenant_schema_registry");

            // Check independent flyway history
            rs = stmt.executeQuery("SELECT COUNT(*) FROM \"" + schema1 + "\".flyway_schema_history WHERE success = true");
            rs.next();
            assertThat(rs.getLong(1)).isGreaterThanOrEqualTo(2L);

            rs = stmt.executeQuery("SELECT COUNT(*) FROM \"" + schema2 + "\".flyway_schema_history WHERE success = true");
            rs.next();
            assertThat(rs.getLong(1)).isGreaterThanOrEqualTo(2L);
        }
    }
}
