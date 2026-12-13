package com.tenant.service.provisioning.service;

import com.tenant.service.provisioning.entity.ProvisioningStatus;

/**
 * Enforces legal provisioning state transitions in Tenant Service:
 * <pre>
 *   PENDING / IN_PROGRESS / FAILED -> READY
 *   PENDING / IN_PROGRESS / FAILED -> FAILED
 *   READY -> READY (idempotent completion; stale failure never overwrites READY)
 * </pre>
 */
public final class TenantProvisioningStateMachine {

    private TenantProvisioningStateMachine() {}

    public static boolean applyCompletion(ProvisioningStatus current) {
        if (current == ProvisioningStatus.READY) {
            return false; // already READY, idempotent no-op
        }
        return true;
    }

    public static boolean applyFailure(ProvisioningStatus current) {
        // Never allow a stale failure event to regress a READY tenant
        return current != ProvisioningStatus.READY;
    }
}
