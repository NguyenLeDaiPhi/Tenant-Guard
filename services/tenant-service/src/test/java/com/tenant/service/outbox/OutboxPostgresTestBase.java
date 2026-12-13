package com.tenant.service.outbox;

import com.tenant.service.membership.service.TenantInvitationEmailSender;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.PostgreSQLContainer;

import java.sql.DriverManager;
import java.sql.SQLException;

@TestPropertySource(properties = {
        "tenant.outbox.relay.enabled=false",
        "spring.rabbitmq.listener.simple.auto-startup=false"
})
public abstract class OutboxPostgresTestBase {

    protected static final String DATABASE_PASSWORD = "postgres_test_password";
    protected static final String TENANT_DATABASE_PASSWORD = "tenant_test_password";

    protected static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("tenantguard")
            .withUsername("postgres")
            .withPassword(DATABASE_PASSWORD);

    static {
        POSTGRES.start();
        try (var connection = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             var statement = connection.createStatement()) {
            statement.execute("CREATE ROLE tenant_service LOGIN PASSWORD '" + TENANT_DATABASE_PASSWORD
                    + "' NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION");
            statement.execute("GRANT CONNECT ON DATABASE tenantguard TO tenant_service");
            statement.execute("GRANT CREATE ON SCHEMA public TO tenant_service");
            statement.execute("CREATE SCHEMA tenant_service AUTHORIZATION tenant_service");
        } catch (SQLException exception) {
            POSTGRES.stop();
            throw new ExceptionInInitializerError(exception);
        }
    }

    @MockitoBean
    protected TenantInvitationEmailSender invitationEmailSender;

    @DynamicPropertySource
    static void registerPostgresProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", () -> "tenant_service");
        registry.add("spring.datasource.password", () -> TENANT_DATABASE_PASSWORD);
        registry.add("spring.flyway.user", () -> "tenant_service");
        registry.add("spring.flyway.password", () -> TENANT_DATABASE_PASSWORD);
        registry.add("auth.jwt.issuer", () -> "http://localhost:8081");
        registry.add("auth.jwt.audience", () -> "tenantguard-api");
        registry.add("auth.jwt.jwk-set-uri", () -> "http://127.0.0.1:18081/.well-known/jwks.json");
    }
}
