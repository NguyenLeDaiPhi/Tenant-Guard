package com.orderservice.messaging.event;

public class ProvisioningEventValidationException extends RuntimeException {

    private final String errorCode;

    public ProvisioningEventValidationException(String errorCode, String message) {
        super(message);
        this.errorCode = errorCode;
    }

    public ProvisioningEventValidationException(String errorCode, String message, Throwable cause) {
        super(message, cause);
        this.errorCode = errorCode;
    }

    public String getErrorCode() {
        return errorCode;
    }
}
