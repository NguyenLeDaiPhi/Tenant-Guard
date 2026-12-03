package com.orderservice.security;

import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "order.service")
public record OrderServiceProperties(String internalSecret) {
    public OrderServiceProperties {
        if (internalSecret == null) internalSecret = "";
    }
}
