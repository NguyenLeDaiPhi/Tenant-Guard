package com.orderservice.tenancy.context;

import java.util.UUID;

/**
 * Thread-local holder for the authorized tenant UUID.
 *
 * <p>The context is populated only after the calling principal has been
 * authenticated and their tenant membership authorized by Tenant Service
 * (ADR-003 §Detailed Workflow). It must never be set from raw, unvalidated
 * client input.
 *
 * <p><strong>Fail-closed contract:</strong> {@link #get()} throws
 * {@link IllegalStateException} when no tenant context has been established,
 * rather than returning {@code null} and silently allowing cross-tenant
 * query leakage.
 *
 * <p><strong>Lifecycle:</strong> Always call {@link #clear()} in a
 * {@code finally} block after the request completes. {@link TenantContextFilter}
 * performs this cleanup automatically for every HTTP request.
 */
public final class TenantContext {

    private static final ThreadLocal<UUID> HOLDER = new ThreadLocal<>();

    // Static utility class — not instantiable.
    private TenantContext() {
        throw new UnsupportedOperationException("TenantContext is a static utility class");
    }

    /**
     * Binds {@code tenantId} to the current thread.
     *
     * <p>Must only be called after successful membership authorization. This
     * method does not perform authorization itself.
     *
     * @param tenantId the authorized tenant UUID; must not be {@code null}
     * @throws IllegalArgumentException if {@code tenantId} is {@code null}
     */
    public static void set(UUID tenantId) {
        if (tenantId == null) {
            throw new IllegalArgumentException("tenantId must not be null");
        }
        HOLDER.set(tenantId);
    }

    /**
     * Returns the tenant UUID bound to the current thread.
     *
     * <p>Implements a fail-closed design: if no tenant has been set the method
     * throws rather than returning {@code null}, preventing accidental
     * cross-tenant data access.
     *
     * @return the authorized tenant UUID
     * @throws IllegalStateException if no tenant context has been established
     *         on the current thread
     */
    public static UUID get() {
        UUID tenantId = HOLDER.get();
        if (tenantId == null) {
            throw new IllegalStateException(
                    "No tenant context established on this thread. " +
                    "Tenant authorization must be completed before accessing tenant data.");
        }
        return tenantId;
    }

    /**
     * Removes the tenant UUID from the current thread.
     *
     * <p>Must be called in a {@code finally} block after every request to
     * prevent context leakage across pooled threads.
     */
    public static void clear() {
        HOLDER.remove();
    }

    /**
     * Returns {@code true} if a tenant UUID has been bound to the current thread.
     *
     * <p>Use this to guard code that is executed on both tenant-scoped and
     * platform-scoped paths. Prefer {@link #get()} in paths where tenant
     * context is mandatory (fail-closed).
     *
     * @return {@code true} iff a tenant context is currently set
     */
    public static boolean hasContext() {
        return HOLDER.get() != null;
    }
}
