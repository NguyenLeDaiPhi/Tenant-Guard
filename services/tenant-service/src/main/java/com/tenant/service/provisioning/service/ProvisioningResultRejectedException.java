package com.tenant.service.provisioning.service;

public class ProvisioningResultRejectedException extends RuntimeException {

    private final String errorCode;

    public ProvisioningResultRejectedException(String errorCode, String message) {
        super(message);
        this.errorCode = errorCode;
    }

    public ProvisioningResultRejectedException(String errorCode, String message, Throwable cause) {
        super(message, cause);
        this.errorCode = errorCode;
    }

    public String getErrorCode() {
        return errorCode;
    }
}
