package com.orderservice.tenancy.authorization;

public class TenantAuthorizationUnavailableException extends RuntimeException {

    public TenantAuthorizationUnavailableException(String message) {
        super(message);
    }
}
