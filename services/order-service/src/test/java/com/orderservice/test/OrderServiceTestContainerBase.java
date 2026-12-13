package com.orderservice.test;

import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;

@TestPropertySource(properties = {
        "spring.rabbitmq.listener.simple.auto-startup=false",
        "spring.rabbitmq.dynamic=false",
        "order.outbox.relay.enabled=false",
        "order.service.internal-secret=test-internal-secret-min-32-chars-long",
        "auth.jwt.jwk-set-uri=http://localhost:8081/.well-known/jwks.json",
        "auth.jwt.issuer=http://localhost:8081",
        "auth.jwt.audience=tenantguard-api"
})
public abstract class OrderServiceTestContainerBase {

    public static final PostgreSQLContainer<?> postgres = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("tenantguard_test")
            .withUsername("postgres")
            .withPassword("postgres");

    static {
        postgres.start();
        try (Connection connection = DriverManager.getConnection(
                postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
             var statement = connection.createStatement()) {
            statement.execute("""
                    CREATE ROLE order_service LOGIN PASSWORD 'order-service-test-password'
                        NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION
                    """);
            statement.execute("""
                    CREATE ROLE order_service_migrator LOGIN PASSWORD 'order-migrator-test-password'
                        NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION
                    """);
            statement.execute("GRANT CONNECT ON DATABASE tenantguard_test TO order_service");
            statement.execute("GRANT CONNECT, CREATE ON DATABASE tenantguard_test TO order_service_migrator");
        } catch (SQLException exception) {
            postgres.stop();
            throw new ExceptionInInitializerError(exception);
        }
    }

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", () -> "order_service");
        registry.add("spring.datasource.password", () -> "order-service-test-password");

        registry.add("order.service.migration.url", postgres::getJdbcUrl);
        registry.add("order.service.migration.username", () -> "order_service_migrator");
        registry.add("order.service.migration.password", () -> "order-migrator-test-password");
    }

    protected static Connection getDirectConnection() throws SQLException {
        return DriverManager.getConnection(postgres.getJdbcUrl(), postgres.getUsername(), postgres.getPassword());
    }
}
