package com.tenant.service.security;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "tenant.internal")
public record TenantInternalSecurityProperties(String serviceToken) {
    public TenantInternalSecurityProperties {
        if (serviceToken == null) {
            serviceToken = "";
        }
    }
}
