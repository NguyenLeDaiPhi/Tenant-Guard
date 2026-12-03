package com.orderservice.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Binds {@code order.service.migration.*} from application.yml.
 * These credentials belong to the {@code order_service_migrator} role, which
 * holds DDL and CREATE SCHEMA privileges. They are used exclusively by
 * {@link PlatformFlywayConfiguration} and the tenant provisioning worker —
 * never by the runtime JPA DataSource.
 */
@ConfigurationProperties(prefix = "order.service.migration")
public record OrderMigrationProperties(
        String username,
        String password,
        String url
) {}
