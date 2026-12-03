package com.orderservice.tenancy.provisioning;

import com.orderservice.config.OrderMigrationProperties;
import com.orderservice.platform.entity.ProvisioningStatus;
import com.orderservice.platform.entity.TenantSchemaRegistry;
import com.orderservice.platform.repository.TenantSchemaRegistryHelper;
import com.orderservice.platform.repository.TenantSchemaRegistryRepository;
import com.orderservice.tenancy.context.SchemaNameDeriver;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.MigrationInfoService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.Optional;
import java.util.UUID;

/**
 * Implements the tenant schema provisioning workflow for Order Service.
 */
@Service
public class TenantProvisioningService {

    private static final Logger log = LoggerFactory.getLogger(TenantProvisioningService.class);

    private static final String TENANT_MIGRATION_LOCATION = "classpath:db/tenant-migration/";
    private static final String TENANT_HISTORY_TABLE = "flyway_schema_history";
    private static final String RUNTIME_ROLE = "order_service";

    private final TenantSchemaRegistryRepository registryRepository;
    private final TenantSchemaRegistryHelper registryHelper;
    private final OrderMigrationProperties migrationProperties;
    private final DataSource dataSource;

    public TenantProvisioningService(TenantSchemaRegistryRepository registryRepository,
                                     TenantSchemaRegistryHelper registryHelper,
                                     OrderMigrationProperties migrationProperties,
                                     DataSource dataSource) {
        this.registryRepository = registryRepository;
        this.registryHelper = registryHelper;
        this.migrationProperties = migrationProperties;
        this.dataSource = dataSource;
    }

    @Transactional
    public ProvisioningResult provision(ProvisioningRequest request) {
        UUID tenantId = request.tenantId();
        String provisioningRequestId = request.provisioningRequestId();

        // 1. Derive schema name
        String schemaName = SchemaNameDeriver.derive(tenantId);

        log.info("Provisioning request: tenantId={}, requestId={}, schema={}",
                tenantId, provisioningRequestId, schemaName);

        // 2. Idempotency check: already READY?
        Optional<TenantSchemaRegistry> existing = registryRepository.findByTenantId(tenantId);
        if (existing.isPresent()) {
            TenantSchemaRegistry reg = existing.get();
            if (reg.getProvisioningStatus() == ProvisioningStatus.READY) {
                log.info("Idempotent return for tenantId={} (already READY)", tenantId);
                return new ProvisioningResult(
                        tenantId,
                        ProvisioningStatus.READY,
                        schemaName,
                        reg.getSchemaVersion(),
                        null,
                        "Tenant schema already provisioned (idempotent).");
            }
        }

        // 3. Acquire transaction-scoped PostgreSQL advisory lock
        long lockKey = advisoryLockKey(tenantId);
        if (!tryAdvisoryLock(lockKey)) {
            log.warn("Advisory lock not acquired for tenantId={} (another provisioning in progress)", tenantId);
            throw new TenantProvisioningException(
                    tenantId,
                    "PROVISIONING",
                    "PROVISIONING_LOCKED",
                    "Another provisioning operation is in progress for this tenant. Retry shortly.",
                    true,
                    null);
        }

        // 4. Update registry to PROVISIONING
        TenantSchemaRegistry registry = upsertToProvisioning(existing, tenantId, schemaName, provisioningRequestId);

        // 5. Execute schema creation and migrations using migrator credentials
        try {
            String schemaVersion = createSchemaAndMigrate(schemaName);
            return markReady(registry, schemaVersion);
        } catch (Exception ex) {
            log.error("Provisioning failed for tenantId={}, schema={}: {}",
                    tenantId, schemaName, ex.getMessage(), ex);
            String errorCode = errorCodeFor(ex);
            String safeMsg = safeErrorMessage(ex);
            registryHelper.recordFailure(tenantId, errorCode, safeMsg);
            throw new TenantProvisioningException(
                    tenantId,
                    "FAILED",
                    errorCode,
                    safeMsg,
                    false,
                    ex);
        }
    }

    @Transactional(readOnly = true)
    public ProvisioningResult getStatus(UUID tenantId) {
        TenantSchemaRegistry reg = registryRepository.findByTenantId(tenantId)
                .orElseThrow(() -> new TenantProvisioningException(
                        tenantId,
                        null,
                        "TENANT_NOT_FOUND",
                        "No provisioning record found for tenant " + tenantId,
                        false,
                        null));

        return new ProvisioningResult(
                tenantId,
                reg.getProvisioningStatus(),
                reg.getSchemaName(),
                reg.getSchemaVersion(),
                reg.getErrorCode(),
                statusMessage(reg.getProvisioningStatus()));
    }

    private TenantSchemaRegistry upsertToProvisioning(Optional<TenantSchemaRegistry> existing,
                                                      UUID tenantId,
                                                      String schemaName,
                                                      String provisioningRequestId) {
        OffsetDateTime now = OffsetDateTime.now();

        if (existing.isPresent()) {
            TenantSchemaRegistry reg = existing.get();
            reg.setProvisioningStatus(ProvisioningStatus.PROVISIONING);
            reg.setSchemaName(schemaName);
            reg.setProvisioningRequestId(provisioningRequestId);
            reg.setErrorCode(null);
            reg.setErrorMessage(null);
            reg.setSchemaVersion(null);
            reg.setUpdatedAt(now);
            return registryRepository.save(reg);
        }

        TenantSchemaRegistry reg = TenantSchemaRegistry.builder()
                .tenantId(tenantId)
                .schemaName(schemaName)
                .provisioningStatus(ProvisioningStatus.PROVISIONING)
                .provisioningRequestId(provisioningRequestId)
                .createdAt(now)
                .updatedAt(now)
                .build();
        return registryRepository.save(reg);
    }

    private ProvisioningResult markReady(TenantSchemaRegistry registry, String schemaVersion) {
        registry.setProvisioningStatus(ProvisioningStatus.READY);
        registry.setSchemaVersion(schemaVersion);
        registry.setErrorCode(null);
        registry.setErrorMessage(null);
        registry.setUpdatedAt(OffsetDateTime.now());
        registryRepository.save(registry);

        log.info("Provisioning READY: tenantId={}, schema={}, version={}",
                registry.getTenantId(), registry.getSchemaName(), schemaVersion);

        return new ProvisioningResult(
                registry.getTenantId(),
                ProvisioningStatus.READY,
                registry.getSchemaName(),
                schemaVersion,
                null,
                "Tenant schema provisioned successfully.");
    }

    private String createSchemaAndMigrate(String schemaName) {
        try (Connection conn = migrationConnection()) {
            conn.setAutoCommit(false);
            try {
                createSchema(conn, schemaName);
                grantSchemaPrivileges(conn, schemaName);
                conn.commit();
            } catch (Exception e) {
                conn.rollback();
                throw e;
            }
        } catch (SQLException ex) {
            throw new RuntimeException("Schema creation or grant failed for schema " + schemaName, ex);
        }

        return runTenantFlyway(schemaName);
    }

    private void createSchema(Connection conn, String schemaName) throws SQLException {
        String sql = "CREATE SCHEMA IF NOT EXISTS \"" + schemaName + "\"";
        log.debug("Executing: {}", sql);
        try (Statement stmt = conn.createStatement()) {
            stmt.execute(sql);
        }
    }

    private void grantSchemaPrivileges(Connection conn, String schemaName) throws SQLException {
        String quotedSchemaName = "\"" + schemaName + "\"";
        execute(conn, "GRANT USAGE ON SCHEMA " + quotedSchemaName + " TO " + RUNTIME_ROLE);
        execute(conn, "GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA "
                + quotedSchemaName + " TO " + RUNTIME_ROLE);
        execute(conn, "ALTER DEFAULT PRIVILEGES IN SCHEMA " + quotedSchemaName
                + " GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO " + RUNTIME_ROLE);
    }

    private String runTenantFlyway(String schemaName) {
        log.info("Running tenant Flyway migration for schema '{}', location: {}",
                schemaName, TENANT_MIGRATION_LOCATION);

        String flywayUrl = migrationProperties.url() != null && !migrationProperties.url().isBlank()
                ? migrationProperties.url() : getDatasourceUrl();
        String flywayUser = migrationProperties.username() != null && !migrationProperties.username().isBlank()
                ? migrationProperties.username() : "postgres";
        String flywayPass = migrationProperties.password() != null
                ? migrationProperties.password() : "";

        Flyway flyway = Flyway.configure()
                .dataSource(flywayUrl, flywayUser, flywayPass)
                .schemas(schemaName)
                .defaultSchema(schemaName)
                .table(TENANT_HISTORY_TABLE)
                .locations(TENANT_MIGRATION_LOCATION)
                .createSchemas(false)
                .baselineOnMigrate(false)
                .validateOnMigrate(true)
                .load();

        var result = flyway.migrate();
        log.info("Tenant Flyway migration complete for schema '{}': {} migration(s) applied, version → {}",
                schemaName, result.migrationsExecuted, result.targetSchemaVersion);

        verifyMigrationState(flyway, schemaName);

        grantOnMigratedTables(schemaName);

        return result.targetSchemaVersion != null ? result.targetSchemaVersion : "0";
    }

    private void grantOnMigratedTables(String schemaName) {
        try (Connection conn = migrationConnection()) {
            grantSchemaPrivileges(conn, schemaName);
        } catch (SQLException ex) {
            log.warn("Could not re-grant DML on tables in schema '{}': {}", schemaName, ex.getMessage());
        }
    }

    private void verifyMigrationState(Flyway flyway, String schemaName) {
        MigrationInfoService infoService = flyway.info();
        boolean anyFailed = Arrays.stream(infoService.applied())
                .anyMatch(info -> info.getState().isFailed());

        if (anyFailed) {
            throw new RuntimeException(
                    "One or more Flyway migrations are in a failed state for schema '" + schemaName + "'.");
        }

        MigrationInfo[] pending = infoService.pending();
        if (pending != null && pending.length > 0) {
            throw new RuntimeException(
                    "Flyway reports " + pending.length + " pending migration(s) for schema '" + schemaName +
                    "'. Not marking READY.");
        }
    }

    private boolean tryAdvisoryLock(long lockKey) {
        Connection conn = DataSourceUtils.getConnection(dataSource);
        try (PreparedStatement ps = conn.prepareStatement("SELECT pg_try_advisory_xact_lock(?)")) {
            ps.setLong(1, lockKey);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getBoolean(1);
            }
        } catch (SQLException ex) {
            log.error("Advisory lock query failed: {}", ex.getMessage(), ex);
            throw new RuntimeException("Failed to acquire provisioning lock", ex);
        } finally {
            DataSourceUtils.releaseConnection(conn, dataSource);
        }
    }

    private static long advisoryLockKey(UUID tenantId) {
        return tenantId.getMostSignificantBits() ^ tenantId.getLeastSignificantBits();
    }

    private Connection migrationConnection() throws SQLException {
        String url = migrationProperties.url() != null && !migrationProperties.url().isBlank()
                ? migrationProperties.url() : getDatasourceUrl();
        String user = migrationProperties.username() != null && !migrationProperties.username().isBlank()
                ? migrationProperties.username() : "postgres";
        String pass = migrationProperties.password() != null ? migrationProperties.password() : "";

        return java.sql.DriverManager.getConnection(url, user, pass);
    }

    private String getDatasourceUrl() {
        try (Connection conn = dataSource.getConnection()) {
            return conn.getMetaData().getURL();
        } catch (SQLException e) {
            return "jdbc:postgresql://localhost:5432/tenantguard";
        }
    }

    private static void execute(Connection conn, String sql) throws SQLException {
        try (Statement stmt = conn.createStatement()) {
            stmt.execute(sql);
        }
    }

    private static String errorCodeFor(Exception ex) {
        if (ex instanceof TenantProvisioningException tpe) {
            return tpe.getErrorCode();
        }
        return "TENANT_SCHEMA_MIGRATION_FAILED";
    }

    private static String safeErrorMessage(Exception ex) {
        if (ex instanceof TenantProvisioningException tpe) {
            return tpe.getMessage();
        }
        return "Tenant schema migration failed.";
    }

    private static String statusMessage(ProvisioningStatus status) {
        return switch (status) {
            case PENDING -> "Provisioning not yet started.";
            case PROVISIONING -> "Provisioning is in progress.";
            case READY -> "Tenant schema is ready.";
            case FAILED -> "Provisioning failed. Retry via the provisioning endpoint.";
        };
    }
}
