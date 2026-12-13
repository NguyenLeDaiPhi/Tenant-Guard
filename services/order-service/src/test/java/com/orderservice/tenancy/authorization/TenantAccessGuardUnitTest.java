package com.orderservice.tenancy.authorization;

import com.orderservice.tenancy.context.TenantContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.AuthenticationCredentialsNotFoundException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class TenantAccessGuardUnitTest {

    @AfterEach
    void tearDown() {
        SecurityContextHolder.clearContext();
        TenantContext.clear();
    }

    @Test
    void rejectsMissingJwtBeforeCallingAuthorizationClient() {
        TenantAuthorizationClient client = mock(TenantAuthorizationClient.class);
        TenantAccessGuard guard = new TenantAccessGuard(client);

        assertThatThrownBy(() -> guard.requireAccess(UUID.randomUUID(), "ORDER_READ"))
                .isInstanceOf(AuthenticationCredentialsNotFoundException.class);
        assertThat(TenantContext.hasContext()).isFalse();
        verifyNoInteractions(client);
    }

    @Test
    void populatesTenantContextOnlyWhenAuthorized() {
        UUID userId = UUID.randomUUID();
        UUID tenantId = UUID.randomUUID();
        setJwtContext(userId, "raw-jwt-token");

        TenantAuthorizationClient client = mock(TenantAuthorizationClient.class);
        when(client.evaluateAccess(eq(tenantId), any(), eq("raw-jwt-token")))
                .thenReturn(TenantAccessDecision.allowed(tenantId, userId, "MEMBER", Set.of("ORDER_READ"), "READY"));

        TenantAccessGuard guard = new TenantAccessGuard(client);
        TenantAccessDecision decision = guard.requireAccess(tenantId, "ORDER_READ");

        assertThat(decision.authorized()).isTrue();
        assertThat(TenantContext.get()).isEqualTo(tenantId);
    }

    @Test
    void mapsDenialsReadinessAndDependencyErrorsWithoutSettingTenantContext() {
        UUID userId = UUID.randomUUID();
        UUID tenantId = UUID.randomUUID();
        setJwtContext(userId, "raw-jwt-token");

        TenantAuthorizationClient client = mock(TenantAuthorizationClient.class);
        TenantAccessGuard guard = new TenantAccessGuard(client);

        when(client.evaluateAccess(eq(tenantId), any(), eq("raw-jwt-token")))
                .thenReturn(TenantAccessDecision.denied("TENANT_NOT_READY", "Pending"))
                .thenReturn(TenantAccessDecision.denied(
                        HttpTenantAuthorizationClient.REASON_DEPENDENCY_UNAVAILABLE, "Down"))
                .thenReturn(TenantAccessDecision.denied("MEMBERSHIP_NOT_FOUND", "No membership"));

        assertThatThrownBy(() -> guard.requireAccess(tenantId, "ORDER_READ"))
                .isInstanceOf(TenantNotReadyException.class);
        assertThat(TenantContext.hasContext()).isFalse();

        assertThatThrownBy(() -> guard.requireAccess(tenantId, "ORDER_READ"))
                .isInstanceOf(TenantAuthorizationUnavailableException.class);
        assertThat(TenantContext.hasContext()).isFalse();

        assertThatThrownBy(() -> guard.requireAccess(tenantId, "ORDER_READ"))
                .isInstanceOf(AccessDeniedException.class)
                .hasMessage("Tenant access denied.");
        assertThat(TenantContext.hasContext()).isFalse();
    }

    private static void setJwtContext(UUID userId, String tokenValue) {
        Jwt jwt = Jwt.withTokenValue(tokenValue)
                .header("alg", "RS256")
                .subject(userId.toString())
                .claim("global_user_id", userId.toString())
                .issuedAt(Instant.now())
                .expiresAt(Instant.now().plusSeconds(300))
                .build();
        JwtAuthenticationToken auth = new JwtAuthenticationToken(jwt, List.of());
        SecurityContextHolder.getContext().setAuthentication(auth);
    }
}
