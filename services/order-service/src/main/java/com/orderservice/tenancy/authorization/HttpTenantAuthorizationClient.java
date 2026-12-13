package com.orderservice.tenancy.authorization;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientResponseException;

import java.util.Set;
import java.util.UUID;

/**
 * Live HTTP authorization client calling Tenant Service's internal access-decision endpoint.
 * <p>
 * Always fails closed on missing credentials, network errors, timeouts, 4xx/5xx responses,
 * or malformed decision payloads. No positive authorization caching is performed (ADR-002).
 */
@Component
public class HttpTenantAuthorizationClient implements TenantAuthorizationClient {

    private static final Logger log = LoggerFactory.getLogger(HttpTenantAuthorizationClient.class);
    private static final String SERVICE_TOKEN_HEADER = "X-Service-Token";
    public static final String REASON_DEPENDENCY_UNAVAILABLE = "DEPENDENCY_UNAVAILABLE";

    private final TenantAuthorizationProperties properties;
    private final RestClient restClient;

    public HttpTenantAuthorizationClient(TenantAuthorizationProperties properties) {
        this.properties = properties;
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(properties.connectTimeout());
        requestFactory.setReadTimeout(properties.readTimeout());
        this.restClient = RestClient.builder()
                .baseUrl(properties.baseUrl())
                .requestFactory(requestFactory)
                .build();
    }

    @Override
    public TenantAccessDecision evaluateAccess(UUID tenantId, TenantAccessRequest request, String bearerJwt) {
        if (tenantId == null || request == null || request.permission() == null || request.permission().isBlank()) {
            return TenantAccessDecision.denied("INVALID_REQUEST", "Tenant ID and permission are required.");
        }
        if (bearerJwt == null || bearerJwt.isBlank()) {
            return TenantAccessDecision.denied("UNAUTHENTICATED", "End-user JWT is required.");
        }
        if (properties.internalServiceToken().isBlank()) {
            log.error("Tenant Service internal service token is not configured; failing closed for tenant {}", tenantId);
            return TenantAccessDecision.denied(
                    REASON_DEPENDENCY_UNAVAILABLE,
                    "Tenant authorization service is not configured.");
        }

        try {
            TenantServiceDecisionBody response = restClient.post()
                    .uri("/internal/v1/tenants/{tenantId}/access-decisions", tenantId)
                    .header(HttpHeaders.AUTHORIZATION, "Bearer " + bearerJwt)
                    .header(SERVICE_TOKEN_HEADER, properties.internalServiceToken())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(request)
                    .retrieve()
                    .body(TenantServiceDecisionBody.class);

            if (response == null) {
                log.warn("Tenant Service returned empty access decision body for tenant {}; failing closed", tenantId);
                return TenantAccessDecision.denied(
                        REASON_DEPENDENCY_UNAVAILABLE,
                        "Empty response from tenant authorization service.");
            }

            if (response.authorized()) {
                return TenantAccessDecision.allowed(
                        response.tenantId(),
                        response.userId(),
                        response.role(),
                        response.permissions(),
                        response.provisioningStatus());
            }

            String reason = response.decisionReason() != null && !response.decisionReason().isBlank()
                    ? response.decisionReason()
                    : "ACCESS_DENIED";
            String message = response.message() != null && !response.message().isBlank()
                    ? response.message()
                    : "Tenant access denied.";
            return new TenantAccessDecision(
                    false,
                    response.tenantId(),
                    response.userId(),
                    response.role(),
                    response.permissions() != null ? response.permissions() : Set.of(),
                    response.provisioningStatus(),
                    reason,
                    message);

        } catch (RestClientResponseException ex) {
            log.warn("Tenant Service authorization call returned HTTP {} for tenant {}; failing closed",
                    ex.getStatusCode().value(), tenantId);
            return TenantAccessDecision.denied(
                    REASON_DEPENDENCY_UNAVAILABLE,
                    "Tenant authorization check failed.");
        } catch (Exception ex) {
            log.warn("Tenant Service unavailable during authorization check for tenant {}: {}",
                    tenantId, ex.getMessage());
            return TenantAccessDecision.denied(
                    REASON_DEPENDENCY_UNAVAILABLE,
                    "Tenant authorization service unavailable.");
        }
    }

    private record TenantServiceDecisionBody(
            boolean authorized,
            UUID tenantId,
            UUID userId,
            String role,
            Set<String> permissions,
            String provisioningStatus,
            String decisionReason,
            String message
    ) {}
}
