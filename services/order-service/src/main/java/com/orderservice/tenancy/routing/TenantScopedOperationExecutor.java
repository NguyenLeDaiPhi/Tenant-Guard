package com.orderservice.tenancy.routing;

import com.orderservice.tenancy.authorization.TenantAccessDecision;
import com.orderservice.tenancy.authorization.TenantAccessGuard;
import com.orderservice.tenancy.context.TenantContext;
import org.springframework.jdbc.datasource.DataSourceUtils;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import javax.sql.DataSource;
import java.sql.Connection;
import java.util.UUID;

/**
 * Application use-case execution boundary for tenant-scoped Order Service operations.
 * <p>
 * Enforces:
 * <ol>
 *   <li>Live authorization and readiness verification via {@link TenantAccessGuard} BEFORE any
 *       tenant schema resolution or SQL execution.</li>
 *   <li>Transaction-bound {@code SET LOCAL search_path} on the exact transactional JDBC connection
 *       via {@link TenantSchemaRouter#setTenantSchema(UUID, Connection)}.</li>
 *   <li>Deterministic {@link TenantContext#clear()} cleanup in {@code finally} on every return and exception.</li>
 * </ol>
 */
@Component
public class TenantScopedOperationExecutor {

    @FunctionalInterface
    public interface TenantWork<T> {
        T execute(Connection connection, TenantAccessDecision decision) throws Exception;
    }

    private final TenantAccessGuard accessGuard;
    private final TenantSchemaRouter schemaRouter;
    private final DataSource dataSource;
    private final TransactionTemplate transactionTemplate;

    public TenantScopedOperationExecutor(
            TenantAccessGuard accessGuard,
            TenantSchemaRouter schemaRouter,
            DataSource dataSource,
            PlatformTransactionManager transactionManager) {
        this.accessGuard = accessGuard;
        this.schemaRouter = schemaRouter;
        this.dataSource = dataSource;
        this.transactionTemplate = new TransactionTemplate(transactionManager);
    }

    public <T> T executeInTenantSchema(
            UUID tenantId,
            String permission,
            String requiredEntitlement,
            boolean requireReady,
            TenantWork<T> work) {
        try {
            TenantAccessDecision decision = accessGuard.requireAccess(
                    tenantId, permission, requiredEntitlement, requireReady);
            UUID authorizedTenantId = TenantContext.get();

            return transactionTemplate.execute(status -> {
                Connection conn = DataSourceUtils.getConnection(dataSource);
                try {
                    schemaRouter.setTenantSchema(authorizedTenantId, conn);
                    return work.execute(conn, decision);
                } catch (RuntimeException re) {
                    throw re;
                } catch (Exception ex) {
                    throw new RuntimeException(
                            "Tenant-scoped execution failed for tenant " + authorizedTenantId, ex);
                } finally {
                    DataSourceUtils.releaseConnection(conn, dataSource);
                }
            });
        } finally {
            TenantContext.clear();
        }
    }
}
