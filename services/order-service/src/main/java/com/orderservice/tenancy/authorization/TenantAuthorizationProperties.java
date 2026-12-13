package com.orderservice.tenancy.authorization;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

@ConfigurationProperties(prefix = "tenant.service")
public record TenantAuthorizationProperties(
        String baseUrl,
        String internalServiceToken,
        Duration connectTimeout,
        Duration readTimeout
) {
    public TenantAuthorizationProperties {
        if (baseUrl == null || baseUrl.isBlank()) {
            baseUrl = "http://localhost:8082";
        }
        if (internalServiceToken == null) {
            internalServiceToken = "";
        }
        if (connectTimeout == null || connectTimeout.isNegative() || connectTimeout.isZero()) {
            connectTimeout = Duration.ofSeconds(2);
        }
        if (readTimeout == null || readTimeout.isNegative() || readTimeout.isZero()) {
            readTimeout = Duration.ofSeconds(3);
        }
    }
}
