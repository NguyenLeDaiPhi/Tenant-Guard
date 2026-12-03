package com.orderservice.config;

import org.flywaydb.core.Flyway;
import org.springframework.context.annotation.Bean;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Configuration;

/**
 * Runs the platform (control-plane) Flyway migration at application startup.
 *
 * <p>Spring Boot's Flyway auto-configuration is disabled ({@code spring.flyway.enabled=false})
 * because the Order Service manages two independent Flyway instances:
 * <ol>
 *   <li>This class — platform migrations in {@code classpath:db/migration/platform/} that
 *       create the {@code order_service} schema and the {@code tenant_schema_registry} table.</li>
 *   <li>A per-tenant migration runner (future component) that applies
 *       {@code classpath:db/tenant-migration/} scripts to each {@code tenant_<32hex>} schema.</li>
 * </ol>
 *
 * <p>Both instances use the {@code order_service_migrator} credentials because they perform DDL
 * and schema creation. The runtime JPA DataSource uses the lower-privileged {@code order_service}
 * role and is configured separately in {@link OrderDataSourceConfiguration}.
 *
 * <p>The Flyway bean's initialization method runs the platform migration. The JPA entity
 * manager factory explicitly depends on that bean so schema validation sees the migrated
 * platform tables.
 */
@Configuration
public class PlatformFlywayConfiguration {

    private static final Logger log = LoggerFactory.getLogger(PlatformFlywayConfiguration.class);

    private static final String PLATFORM_SCHEMA          = "order_service";
    private static final String HISTORY_TABLE            = "order_service_flyway_schema_history";
    private static final String MIGRATION_LOCATION       = "classpath:db/migration/platform/";

    private final OrderMigrationProperties migrationProperties;

    public PlatformFlywayConfiguration(OrderMigrationProperties migrationProperties) {
        this.migrationProperties = migrationProperties;
    }

    /**
     * Executes the platform Flyway migration synchronously during context startup.
     *
     * <ul>
     *   <li>{@code createSchemas(true)} — the migrator role creates {@code order_service} if
     *       absent; the runtime role never needs CREATE privileges.</li>
     *   <li>{@code baselineOnMigrate(false)} — no implicit baseline; migrations must be clean.</li>
     *   <li>{@code validateOnMigrate(true)} — default; checksums are verified before each run.</li>
     * </ul>
     */
    @Bean(initMethod = "migrate")
    public Flyway platformFlyway() {
        log.info("Running Order Service platform Flyway migration (schema: {}, location: {})",
                PLATFORM_SCHEMA, MIGRATION_LOCATION);

        return Flyway.configure()
                .dataSource(
                        migrationProperties.url(),
                        migrationProperties.username(),
                        migrationProperties.password()
                )
                .schemas(PLATFORM_SCHEMA)
                .defaultSchema(PLATFORM_SCHEMA)
                .table(HISTORY_TABLE)
                .locations(MIGRATION_LOCATION)
                .createSchemas(true)
                .baselineOnMigrate(false)
                .validateOnMigrate(true)
                .load();
    }
}
