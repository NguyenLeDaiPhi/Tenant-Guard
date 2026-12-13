package com.orderservice.tenancy.provisioning;

import com.orderservice.config.OrderMigrationProperties;
import com.orderservice.platform.entity.ProvisioningStatus;
import com.orderservice.platform.entity.TenantSchemaRegistry;
import com.orderservice.platform.repository.TenantSchemaRegistryRepository;
import com.orderservice.tenancy.context.SchemaNameDeriver;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.MigrationInfoService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.UUID;

/**
 * Orchestrates tenant schema provisioning in the Order Service using short metadata
 * transactions, a PostgreSQL session advisory lock during DDL/Flyway execution, and
 * transactional outbox result recording.
 */
@Service
public class TenantProvisioningService {

    private static final Logger log = LoggerFactory.getLogger(TenantProvisioningService.class);

    private static final String TENANT_HISTORY_TABLE = "flyway_schema_history";
    private static final String RUNTIME_ROLE = "order_service";

    private final TenantSchemaRegistryRepository registryRepository;
    private final TenantProvisioningPersistenceService persistenceService;
    private final OrderMigrationProperties migrationProperties;
    private final DataSource dataSource;
    private final OrderProvisioningMetrics metrics;
    private final String tenantMigrationLocation;

    public TenantProvisioningService(
            TenantSchemaRegistryRepository registryRepository,
            TenantProvisioningPersistenceService persistenceService,
            OrderMigrationProperties migrationProperties,
            DataSource dataSource,
            OrderProvisioningMetrics metrics,
            @Value("${order.service.migration.tenant-locations:classpath:db/tenant-migration/}")
            String tenantMigrationLocation) {
        this.registryRepository = registryRepository;
        this.persistenceService = persistenceService;
        this.migrationProperties = migrationProperties;
        this.dataSource = dataSource;
        this.metrics = metrics;
        this.tenantMigrationLocation = tenantMigrationLocation;
    }

    public ProvisioningResult provision(ProvisioningRequest request) {
        return executeProvisioning(
                request.tenantId(),
                request.provisioningRequestId(),
                null,
                null);
    }

    public ProvisioningResult provisionFromEvent(
            UUID eventId,
            String eventType,
            UUID tenantId,
            UUID provisioningRequestId) {
        if (eventId == null) {
            throw new IllegalArgumentException("eventId must not be null");
        }
        if (provisioningRequestId == null) {
            throw new IllegalArgumentException("provisioningRequestId must not be null");
        }
        return executeProvisioning(
                tenantId,
                provisioningRequestId.toString(),
                eventId,
                eventType);
    }

    public void recordTerminalConsumerFailure(
            UUID eventId,
            String eventType,
            UUID tenantId,
            UUID provisioningRequestId,
            String errorCode,
            String safeMessage) {
        persistenceService.completeFailure(
                tenantId,
                provisioningRequestId != null ? provisioningRequestId.toString() : null,
                eventId,
                eventType,
                errorCode,
                safeMessage,
                true);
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

    private ProvisioningResult executeProvisioning(
            UUID tenantId,
            String provisioningRequestId,
            UUID eventId,
            String eventType) {

        String schemaName = SchemaNameDeriver.derive(tenantId);
        Instant startedAt = Instant.now();

        log.info("Starting provisioning check: eventId={}, eventType={}, tenantId={}, provisioningRequestId={}, schema={}",
                eventId, eventType, tenantId, provisioningRequestId, schemaName);

        // Short Tx 1: Idempotency check + row-locked transition to PROVISIONING
        TenantProvisioningPersistenceService.BeginResult beginResult =
                persistenceService.beginProvisioning(tenantId, schemaName, provisioningRequestId, eventId, eventType);

        if (beginResult.action() != TenantProvisioningPersistenceService.BeginAction.PROCEED) {
            metrics.recordDuplicate();
            log.info("Idempotent provisioning return: eventId={}, tenantId={}, provisioningRequestId={}, status={}",
                    eventId, tenantId, provisioningRequestId, beginResult.existingResult().provisioningStatus());
            return beginResult.existingResult();
        }

        // Non-transactional DDL + Flyway phase guarded by PostgreSQL session advisory lock
        try {
            String schemaVersion = createSchemaAndMigrateWithAdvisoryLock(tenantId, schemaName);

            // Short Tx 2a: Persist READY + processed_events + TenantProvisioningCompleted outbox
            ProvisioningResult result = persistenceService.completeSuccess(
                    tenantId, schemaName, provisioningRequestId, eventId, eventType, schemaVersion);

            metrics.recordSuccess(Duration.between(startedAt, Instant.now()));
            log.info("Provisioning completed READY: eventId={}, tenantId={}, provisioningRequestId={}, schema={}, version={}",
                    eventId, tenantId, provisioningRequestId, schemaName, schemaVersion);
            return result;

        } catch (TenantProvisioningException tpe) {
            if (tpe.isConflict()) {
                throw tpe;
            }
            metrics.recordFailure();
            persistenceService.completeFailure(
                    tenantId, provisioningRequestId, eventId, eventType,
                    tpe.getErrorCode(), tpe.getMessage(), true);
            throw tpe;

        } catch (Exception ex) {
            metrics.recordFailure();
            String errorCode = errorCodeFor(ex);
            String safeMsg = safeErrorMessage(ex);
            log.error("Provisioning failed: eventId={}, tenantId={}, provisioningRequestId={}, schema={}, errorCode={}",
                    eventId, tenantId, provisioningRequestId, schemaName, errorCode, ex);

            persistenceService.completeFailure(
                    tenantId, provisioningRequestId, eventId, eventType,
                    errorCode, safeMsg, true);

            throw new TenantProvisioningException(
                    tenantId,
                    "FAILED",
                    errorCode,
                    safeMsg,
                    false,
                    ex);
        }
    }

    private String createSchemaAndMigrateWithAdvisoryLock(UUID tenantId, String schemaName) {
        if (!SchemaNameDeriver.isValid(schemaName)) {
            throw new IllegalStateException("Derived schema name failed allowlist validation: " + schemaName);
        }

        long lockKey = advisoryLockKey(tenantId);
        try (Connection lockConn = migrationConnection()) {
            if (!trySessionAdvisoryLock(lockConn, lockKey)) {
                log.warn("PostgreSQL advisory lock already held for tenantId={}", tenantId);
                throw new TenantProvisioningException(
                        tenantId,
                        "PROVISIONING",
                        "PROVISIONING_LOCKED",
                        "Another provisioning operation holds the schema lock for this tenant. Retry shortly.",
                        true,
                        null);
            }
            try {
                createSchemaAndGrant(lockConn, schemaName);
                return runTenantFlyway(schemaName);
            } finally {
                releaseSessionAdvisoryLock(lockConn, lockKey);
            }
        } catch (TenantProvisioningException tpe) {
            throw tpe;
        } catch (SQLException ex) {
            throw new RuntimeException("Schema creation or migration lock acquisition failed for schema " + schemaName, ex);
        }
    }

    private void createSchemaAndGrant(Connection conn, String schemaName) throws SQLException {
        conn.setAutoCommit(false);
        try {
            createSchema(conn, schemaName);
            grantSchemaPrivileges(conn, schemaName);
            conn.commit();
        } catch (Exception e) {
            conn.rollback();
            throw e;
        } finally {
            conn.setAutoCommit(true);
        }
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
                schemaName, tenantMigrationLocation);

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
                .locations(tenantMigrationLocation)
                .createSchemas(false)
                .baselineOnMigrate(false)
                .validateOnMigrate(true)
                .load();

        var result = flyway.migrate();
        log.info("Tenant Flyway migration complete for schema '{}': {} migration(s) applied, version -> {}",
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

    private boolean trySessionAdvisoryLock(Connection conn, long lockKey) throws SQLException {
        try (PreparedStatement ps = conn.prepareStatement("SELECT pg_try_advisory_lock(?)")) {
            ps.setLong(1, lockKey);
            try (ResultSet rs = ps.executeQuery()) {
                return rs.next() && rs.getBoolean(1);
            }
        }
    }

    private void releaseSessionAdvisoryLock(Connection conn, long lockKey) {
        try (PreparedStatement ps = conn.prepareStatement("SELECT pg_advisory_unlock(?)")) {
            ps.setLong(1, lockKey);
            ps.execute();
        } catch (SQLException ex) {
            log.warn("Failed to release PostgreSQL advisory lock {}: {}", lockKey, ex.getMessage());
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

        return DriverManager.getConnection(url, user, pass);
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
            case FAILED -> "Provisioning failed. Retry via provisioning replay or endpoint.";
        };
    }
}
