package com.orderservice.tenancy.provisioning;

import com.orderservice.platform.entity.ProvisioningStatus;

/**
 * Enforces legal provisioning lifecycle transitions in Order Service:
 * <pre>
 *   PENDING      -> PROVISIONING
 *   PROVISIONING -> READY | FAILED | PROVISIONING (only after lease expiration)
 *   FAILED       -> PROVISIONING (controlled retry)
 *   READY        -> READY (idempotent read-only return; never regresses to FAILED or PROVISIONING)
 * </pre>
 */
public final class ProvisioningStateMachine {

    private ProvisioningStateMachine() {}

    public static void requireCanStart(ProvisioningStatus currentStatus, boolean leaseExpired) {
        if (currentStatus == null) {
            return;
        }
        switch (currentStatus) {
            case PENDING, FAILED -> {
                // Legal start/retry transition
            }
            case PROVISIONING -> {
                if (!leaseExpired) {
                    throw new IllegalStateException(
                            "Cannot start provisioning while status is PROVISIONING and lease is active");
                }
            }
            case READY -> throw new IllegalStateException(
                    "Cannot transition READY tenant schema back to PROVISIONING");
        }
    }

    public static void requireCanComplete(ProvisioningStatus currentStatus) {
        if (currentStatus != ProvisioningStatus.PROVISIONING && currentStatus != ProvisioningStatus.READY) {
            throw new IllegalStateException(
                    "Cannot complete provisioning from state " + currentStatus);
        }
    }

    public static boolean canFail(ProvisioningStatus currentStatus) {
        return currentStatus != ProvisioningStatus.READY;
    }
}
