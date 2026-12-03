package com.orderservice.tenancy.provisioning;

import java.util.UUID;

/**
 * Thrown when tenant provisioning for the Order Service encounters a structured failure.
 *
 * <p>The {@code errorCode} field carries a machine-readable code for structured
 * error responses (e.g. {@code "INVALID_TENANT_ID"}, {@code "PROVISIONING_LOCKED"},
 * {@code "TENANT_SCHEMA_MIGRATION_FAILED"}).
 */
public class TenantProvisioningException extends RuntimeException {

    private final UUID tenantId;
    private final String provisioningStatus;
    private final String errorCode;
    private final boolean conflict;

    public TenantProvisioningException(String errorCode, String message) {
        this(null, null, errorCode, message, false, null);
    }

    public TenantProvisioningException(String errorCode, String message, boolean conflict) {
        this(null, null, errorCode, message, conflict, null);
    }

    public TenantProvisioningException(String errorCode, String message, Throwable cause) {
        this(null, null, errorCode, message, false, cause);
    }

    public TenantProvisioningException(UUID tenantId, String provisioningStatus, String errorCode, String message, boolean conflict, Throwable cause) {
        super(message, cause);
        this.tenantId = tenantId;
        this.provisioningStatus = provisioningStatus;
        this.errorCode = errorCode;
        this.conflict = conflict;
    }

    public UUID getTenantId() {
        return tenantId;
    }

    public String getProvisioningStatus() {
        return provisioningStatus;
    }

    public String getErrorCode() {
        return errorCode;
    }

    public boolean isConflict() {
        return conflict;
    }
}
