package com.orderservice.tenancy.routing;

import com.orderservice.tenancy.context.TenantContext;
import com.orderservice.tenancy.provisioning.ProvisioningRequest;
import com.orderservice.tenancy.provisioning.TenantProvisioningService;
import com.orderservice.test.OrderServiceTestContainerBase;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest
class TenantSchemaIsolationTest extends OrderServiceTestContainerBase {

    @Autowired
    private TenantProvisioningService provisioningService;

    @Autowired
    private TenantSchemaRouter router;

    @Autowired
    private DataSource dataSource;

    private UUID tenant1;
    private UUID tenant2;

    @BeforeEach
    void initTenants() {
        tenant1 = UUID.randomUUID();
        tenant2 = UUID.randomUUID();

        provisioningService.provision(new ProvisioningRequest(tenant1, "init-t1"));
        provisioningService.provision(new ProvisioningRequest(tenant2, "init-t2"));
    }

    @AfterEach
    void clearTenant() {
        TenantContext.clear();
    }

    @Test
    void testTenantDataIsolationAcrossSchemas() throws Exception {
        UUID order1Id = UUID.randomUUID();
        UUID order2Id = UUID.randomUUID();
        Instant now = Instant.now();

        // Insert order into Tenant 1 schema
        try (Connection conn = dataSource.getConnection()) {
            conn.setAutoCommit(false);
            try {
                router.setTenantSchema(tenant1, conn);
                try (PreparedStatement ps = conn.prepareStatement(
                        "INSERT INTO orders (id, reference, status, created_at, updated_at) VALUES (?, ?, ?, ?, ?)")) {
                    ps.setObject(1, order1Id);
                    ps.setString(2, "REF-T1-100");
                    ps.setString(3, "CONFIRMED");
                    ps.setTimestamp(4, Timestamp.from(now));
                    ps.setTimestamp(5, Timestamp.from(now));
                    ps.executeUpdate();
                }
                conn.commit();
            } catch (Exception e) {
                conn.rollback();
                throw e;
            }
        }

        // Insert order into Tenant 2 schema
        try (Connection conn = dataSource.getConnection()) {
            conn.setAutoCommit(false);
            try {
                router.setTenantSchema(tenant2, conn);
                try (PreparedStatement ps = conn.prepareStatement(
                        "INSERT INTO orders (id, reference, status, created_at, updated_at) VALUES (?, ?, ?, ?, ?)")) {
                    ps.setObject(1, order2Id);
                    ps.setString(2, "REF-T2-200");
                    ps.setString(3, "PENDING");
                    ps.setTimestamp(4, Timestamp.from(now));
                    ps.setTimestamp(5, Timestamp.from(now));
                    ps.executeUpdate();
                }
                conn.commit();
            } catch (Exception e) {
                conn.rollback();
                throw e;
            }
        }

        // Verify Tenant 1 cannot observe Tenant 2 records
        try (Connection conn = dataSource.getConnection()) {
            conn.setAutoCommit(false);
            try {
                router.setTenantSchema(tenant1, conn);

                try (Statement stmt = conn.createStatement();
                     ResultSet rs = stmt.executeQuery("SELECT COUNT(*) FROM orders")) {
                    rs.next();
                    assertThat(rs.getLong(1)).isEqualTo(1L);
                }

                try (PreparedStatement ps = conn.prepareStatement("SELECT reference FROM orders WHERE id = ?")) {
                    ps.setObject(1, order1Id);
                    try (ResultSet rs = ps.executeQuery()) {
                        assertThat(rs.next()).isTrue();
                        assertThat(rs.getString("reference")).isEqualTo("REF-T1-100");
                    }
                }

                try (PreparedStatement ps = conn.prepareStatement("SELECT reference FROM orders WHERE id = ?")) {
                    ps.setObject(1, order2Id);
                    try (ResultSet rs = ps.executeQuery()) {
                        assertThat(rs.next()).isFalse();
                    }
                }
            } finally {
                conn.rollback();
            }
        }

        // Verify Tenant 2 cannot observe Tenant 1 records
        try (Connection conn = dataSource.getConnection()) {
            conn.setAutoCommit(false);
            try {
                router.setTenantSchema(tenant2, conn);

                try (Statement stmt = conn.createStatement();
                     ResultSet rs = stmt.executeQuery("SELECT COUNT(*) FROM orders")) {
                    rs.next();
                    assertThat(rs.getLong(1)).isEqualTo(1L);
                }

                try (PreparedStatement ps = conn.prepareStatement("SELECT reference FROM orders WHERE id = ?")) {
                    ps.setObject(1, order2Id);
                    try (ResultSet rs = ps.executeQuery()) {
                        assertThat(rs.next()).isTrue();
                        assertThat(rs.getString("reference")).isEqualTo("REF-T2-200");
                    }
                }

                try (PreparedStatement ps = conn.prepareStatement("SELECT reference FROM orders WHERE id = ?")) {
                    ps.setObject(1, order1Id);
                    try (ResultSet rs = ps.executeQuery()) {
                        assertThat(rs.next()).isFalse();
                    }
                }
            } finally {
                conn.rollback();
            }
        }
    }

    @Test
    void testFailClosedOnMissingTenantContext() {
        assertThatThrownBy(TenantContext::get)
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("No tenant context established");
    }

    @Test
    void testConnectionReuseDoesNotRetainTenantSearchPath() throws Exception {
        try (Connection conn = dataSource.getConnection()) {
            conn.setAutoCommit(false);
            router.setTenantSchema(tenant1, conn);
            conn.commit();
        }

        try (Connection conn = dataSource.getConnection()) {
            conn.setAutoCommit(false);
            try (Statement stmt = conn.createStatement()) {
                assertThatThrownBy(() -> stmt.executeQuery("SELECT * FROM orders"))
                        .isInstanceOf(Exception.class);
            } finally {
                conn.rollback();
            }
        }
    }
}
