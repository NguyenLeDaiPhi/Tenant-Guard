package com.orderservice.tenancy.authorization;

public class TenantNotReadyException extends RuntimeException {

    private final String provisioningStatus;

    public TenantNotReadyException(String provisioningStatus, String message) {
        super(message);
        this.provisioningStatus = provisioningStatus;
    }

    public String getProvisioningStatus() {
        return provisioningStatus;
    }
}
