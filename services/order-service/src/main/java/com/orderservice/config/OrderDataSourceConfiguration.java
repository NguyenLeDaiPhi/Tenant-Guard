package com.orderservice.config;

import com.zaxxer.hikari.HikariConfig;
import com.zaxxer.hikari.HikariDataSource;
import jakarta.persistence.EntityManagerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.DependsOn;
import org.springframework.context.annotation.Primary;
import org.springframework.orm.jpa.JpaTransactionManager;
import org.springframework.orm.jpa.LocalContainerEntityManagerFactoryBean;
import org.springframework.orm.jpa.vendor.HibernateJpaVendorAdapter;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.EnableTransactionManagement;

import javax.sql.DataSource;
import java.util.HashMap;
import java.util.Map;

/**
 * Runtime DataSource configuration for the Order Service.
 *
 * <p>This DataSource is used by JPA for all platform-schema queries (e.g. reading and writing
 * {@code order_service.tenant_schema_registry}). It connects as the {@code order_service} role,
 * which holds only SELECT / INSERT / UPDATE / DELETE on tables in the {@code order_service}
 * schema — no DDL, no CREATE SCHEMA.
 *
 * <p>HikariCP settings are tuned for a service that runs platform-schema reads alongside
 * per-tenant transactional work. Adjust {@code maximumPoolSize} and timeouts for production.
 *
 * <p>Hibernate's {@code default_schema} is set to {@code order_service} so that
 * {@link com.orderservice.platform.entity.TenantSchemaRegistry} can be validated against
 * the platform schema without every entity needing an explicit {@code schema} attribute.
 * Per-tenant queries always use transaction-local {@code SET LOCAL search_path} instead of
 * this default — see ADR-003.
 */
@Configuration
@EnableTransactionManagement
public class OrderDataSourceConfiguration {

    private static final String PLATFORM_SCHEMA   = "order_service";
    private static final String ENTITY_PACKAGE    = "com.orderservice.platform.entity";

    @Value("${spring.datasource.url}")
    private String datasourceUrl;

    @Value("${spring.datasource.username}")
    private String datasourceUsername;

    @Value("${spring.datasource.password}")
    private String datasourcePassword;

    // -------------------------------------------------------------------------
    // DataSource
    // -------------------------------------------------------------------------

    @Bean
    @Primary
    public DataSource orderDataSource() {
        HikariConfig config = new HikariConfig();
        config.setJdbcUrl(datasourceUrl);
        config.setUsername(datasourceUsername);
        config.setPassword(datasourcePassword);
        config.setDriverClassName("org.postgresql.Driver");

        // Pool sizing — conservative defaults, override via env / YAML in production
        config.setMaximumPoolSize(10);
        config.setMinimumIdle(2);
        config.setConnectionTimeout(30_000);   // ms — wait for a free connection
        config.setIdleTimeout(600_000);         // ms — idle connection eviction
        config.setMaxLifetime(1_800_000);       // ms — maximum connection lifetime

        // Safety: reset search_path on every connection acquisition so tenant
        // context never bleeds across pool reuses (defence-in-depth; SET LOCAL
        // already resets at transaction boundary per ADR-003).
        config.setConnectionInitSql(
                "SET search_path TO " + PLATFORM_SCHEMA + ", pg_catalog"
        );

        config.setPoolName("order-service-runtime-pool");

        return new HikariDataSource(config);
    }

    // -------------------------------------------------------------------------
    // JPA / Hibernate
    // -------------------------------------------------------------------------

    @Bean
    @Primary
    @DependsOn("platformFlyway")
    public LocalContainerEntityManagerFactoryBean entityManagerFactory(DataSource orderDataSource) {
        LocalContainerEntityManagerFactoryBean emf = new LocalContainerEntityManagerFactoryBean();
        emf.setDataSource(orderDataSource);
        emf.setPackagesToScan(ENTITY_PACKAGE);
        emf.setJpaVendorAdapter(new HibernateJpaVendorAdapter());
        emf.setJpaPropertyMap(hibernateProperties());
        return emf;
    }

    @Bean
    @Primary
    public PlatformTransactionManager transactionManager(EntityManagerFactory entityManagerFactory) {
        return new JpaTransactionManager(entityManagerFactory);
    }

    // -------------------------------------------------------------------------
    // Hibernate properties
    // -------------------------------------------------------------------------

    private Map<String, Object> hibernateProperties() {
        Map<String, Object> props = new HashMap<>();

        // DDL strategy: validate only — Flyway owns the schema
        props.put("hibernate.hbm2ddl.auto", "validate");

        // Platform schema default — JPA entities resolve unqualified table names here
        props.put("hibernate.default_schema", PLATFORM_SCHEMA);

        // Disable Open Session In View (already set in YAML, mirrored here for safety)
        props.put("hibernate.enable_lazy_load_no_trans", "false");

        // SQL dialect — Hibernate 6+ auto-detects, but explicit is clearer
        props.put("hibernate.dialect", "org.hibernate.dialect.PostgreSQLDialect");

        // Log SQL in development; override via externalized config
        props.put("hibernate.show_sql", "false");
        props.put("hibernate.format_sql", "false");

        return props;
    }
}
