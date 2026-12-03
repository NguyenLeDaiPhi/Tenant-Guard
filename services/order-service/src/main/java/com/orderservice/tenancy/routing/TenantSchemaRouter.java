package com.orderservice.tenancy.routing;

import com.orderservice.tenancy.context.SchemaNameDeriver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import javax.sql.DataSource;
import java.sql.Connection;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;

/**
 * Sets the transaction-local PostgreSQL {@code search_path} for a tenant schema.
 *
 * <h2>ADR-003 routing mechanism</h2>
 * <p>This component implements the primary routing decision from ADR-003:
 * <pre>
 *   SET LOCAL search_path TO "tenant_&lt;32-hex&gt;", pg_catalog;
 * </pre>
 *
 * <p>{@code SET LOCAL} is scoped to the current transaction. PostgreSQL restores
 * the previous {@code search_path} at {@code COMMIT} or {@code ROLLBACK}, so the
 * pool connection is clean when it is returned. This is the only mechanism used
 * for per-tenant routing — Hibernate multi-tenancy is explicitly excluded (ADR-003
 * §"Evaluated alternative: Hibernate multi-tenancy").
 *
 * <h2>Usage contract</h2>
 * <ul>
 *   <li>{@link #setTenantSchema(UUID, Connection)} must be called <strong>within
 *       an active transaction</strong> on the supplied connection. {@code SET LOCAL}
 *       has no effect outside a transaction.</li>
 *   <li>All tenant-data SQL must execute on the <em>same physical connection</em>
 *       and within the same transaction after the {@code SET LOCAL}.</li>
 *   <li>Schema names are derived from the UUID by {@link SchemaNameDeriver};
 *       no external string is ever used as an identifier.</li>
 * </ul>
 *
 * <h2>Security</h2>
 * <p>The schema identifier is constructed exclusively from a parsed {@link UUID}
 * via {@link SchemaNameDeriver}, which validates the output against
 * {@code ^tenant_[a-f0-9]{32}$}. The resulting string is double-quoted as a
 * PostgreSQL identifier. External strings, header values, and slugs are never
 * used as SQL identifiers.
 */
@Component
public class TenantSchemaRouter {

    private static final Logger log = LoggerFactory.getLogger(TenantSchemaRouter.class);

    private final DataSource dataSource;

    public TenantSchemaRouter(DataSource dataSource) {
        this.dataSource = dataSource;
    }

    // -------------------------------------------------------------------------
    // Core routing — SET LOCAL search_path
    // -------------------------------------------------------------------------

    /**
     * Issues {@code SET LOCAL search_path TO "tenant_&lt;hex&gt;", pg_catalog} on the
     * supplied connection.
     *
     * <p>The caller is responsible for:
     * <ul>
     *   <li>Ensuring an active transaction is open on {@code connection}.</li>
     *   <li>Executing all tenant-data SQL on the same connection within the same
     *       transaction.</li>
     *   <li>Committing or rolling back the transaction (which releases the
     *       {@code SET LOCAL} effect).</li>
     * </ul>
     *
     * @param tenantId   the authorized tenant UUID
     * @param connection the transaction-bound JDBC connection
     * @throws IllegalArgumentException if {@code tenantId} is {@code null}
     * @throws SQLException             if the {@code SET LOCAL} statement fails
     */
    public void setTenantSchema(UUID tenantId, Connection connection) throws SQLException {
        String schemaName = SchemaNameDeriver.derive(tenantId); // validated UUID → safe hex string

        // Build the SQL statement. The schema name is double-quoted as a PostgreSQL
        // identifier. Because it is derived from a UUID (hex chars only, preceded by
        // the literal prefix "tenant_"), it is safe to embed inside double-quotes.
        String sql = "SET LOCAL search_path TO \"" + schemaName + "\", pg_catalog";

        log.debug("Routing tenant {} → schema '{}' (SET LOCAL search_path)", tenantId, schemaName);

        try (Statement stmt = connection.createStatement()) {
            stmt.execute(sql);
        }
    }

    // -------------------------------------------------------------------------
    // Convenience wrapper — obtains a connection from the DataSource
    // -------------------------------------------------------------------------

    /**
     * Functional interface for work that runs within a tenant schema context
     * and may throw a checked exception.
     *
     * @param <T> the result type
     */
    @FunctionalInterface
    public interface ThrowingSupplier<T> {
        T get() throws Exception;
    }

    /**
     * Obtains a connection from the {@link DataSource}, sets the
     * transaction-local {@code search_path} for the given tenant, executes
     * {@code work}, and returns the result.
     *
     * <p><strong>Transaction requirement:</strong> this method does <em>not</em>
     * manage transactions itself. The caller must ensure a Spring transaction is
     * already active so that the acquired connection is the transaction-bound
     * connection and {@code SET LOCAL} takes effect. Annotate the calling method
     * with {@code @Transactional}.
     *
     * <p>When {@code work} throws, the exception is re-thrown as-is if it is a
     * {@link RuntimeException}; otherwise it is wrapped in a {@link RuntimeException}.
     * The caller's {@code @Transactional} boundary handles rollback.
     *
     * @param tenantId the authorized tenant UUID
     * @param work     the work to execute within the tenant schema context
     * @param <T>      the return type
     * @return the value returned by {@code work}
     * @throws RuntimeException if {@code work} throws or if the connection/SQL fails
     */
    public <T> T withTenantSchema(UUID tenantId, ThrowingSupplier<T> work) {
        try (Connection connection = dataSource.getConnection()) {
            setTenantSchema(tenantId, connection);
            return work.get();
        } catch (RuntimeException re) {
            throw re;
        } catch (Exception e) {
            throw new RuntimeException(
                    "Error executing work in tenant schema for tenant " + tenantId, e);
        }
    }
}
