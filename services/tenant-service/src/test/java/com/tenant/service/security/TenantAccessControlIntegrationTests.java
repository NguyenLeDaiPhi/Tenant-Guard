package com.tenant.service.security;

import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.proc.SecurityContext;
import com.sun.net.httpserver.HttpServer;
import com.tenant.service.membership.service.TenantInvitationEmailSender;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.testcontainers.containers.PostgreSQLContainer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Import(TenantAccessControlIntegrationTests.JwtTestConfig.class)
class TenantAccessControlIntegrationTests {

    private static final String ISSUER = "http://localhost:8081";
    private static final String AUDIENCE = "tenantguard-api";
    private static final String KEY_ID = "tenantguard-access-test";
    private static final String SERVICE_TOKEN = "test-tenant-internal-service-token-32chars";
    private static final String DB_PASSWORD = "postgres_test_password";
    private static final String TENANT_DB_PASSWORD = "tenant_test_password";
    private static final KeyPair SIGNING_KEY = generateKeyPair();

    private static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("postgres:16-alpine")
            .withDatabaseName("tenantguard")
            .withUsername("postgres")
            .withPassword(DB_PASSWORD);
    private static final HttpServer JWKS_SERVER = startJwksServer();

    static {
        POSTGRES.start();
        try (var connection = DriverManager.getConnection(
                POSTGRES.getJdbcUrl(), POSTGRES.getUsername(), POSTGRES.getPassword());
             var statement = connection.createStatement()) {
            statement.execute("CREATE ROLE tenant_service LOGIN PASSWORD '" + TENANT_DB_PASSWORD
                    + "' NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION");
            statement.execute("GRANT CONNECT ON DATABASE tenantguard TO tenant_service");
            statement.execute("GRANT CREATE ON SCHEMA public TO tenant_service");
            statement.execute("CREATE SCHEMA tenant_service AUTHORIZATION tenant_service");
        } catch (SQLException exception) {
            POSTGRES.stop();
            throw new ExceptionInInitializerError(exception);
        }
    }

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private JwtEncoder jwtEncoder;

    @MockitoBean
    private TenantInvitationEmailSender invitationEmailSender;

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", POSTGRES::getJdbcUrl);
        registry.add("spring.datasource.username", () -> "tenant_service");
        registry.add("spring.datasource.password", () -> TENANT_DB_PASSWORD);
        registry.add("spring.flyway.user", () -> "tenant_service");
        registry.add("spring.flyway.password", () -> TENANT_DB_PASSWORD);
        registry.add("auth.jwt.issuer", () -> ISSUER);
        registry.add("auth.jwt.audience", () -> AUDIENCE);
        registry.add("auth.jwt.jwk-set-uri",
                () -> "http://127.0.0.1:" + JWKS_SERVER.getAddress().getPort() + "/.well-known/jwks.json");
        registry.add("tenant.internal.service-token", () -> SERVICE_TOKEN);
        registry.add("tenant.outbox.relay.enabled", () -> "false");
        registry.add("spring.rabbitmq.dynamic", () -> "false");
        registry.add("spring.rabbitmq.listener.simple.auto-startup", () -> "false");
    }

    @BeforeEach
    void cleanDatabase() {
        jdbcTemplate.update("DELETE FROM tenant_service.processed_events");
        jdbcTemplate.update("DELETE FROM tenant_service.outbox_events");
        jdbcTemplate.update("DELETE FROM tenant_service.tenant_provisioning");
        jdbcTemplate.update("DELETE FROM tenant_service.subscription_entitlements");
        jdbcTemplate.update("DELETE FROM tenant_service.tenant_subscriptions");
        jdbcTemplate.update("DELETE FROM tenant_service.tenants");
    }

    @Test
    void internalEndpointRequiresBothServiceTokenAndValidUserJwt() throws Exception {
        UUID ownerId = UUID.randomUUID();
        UUID tenantId = createTenant(ownerId, "FREE");

        // Valid user JWT without X-Service-Token -> 401
        mockMvc.perform(post("/internal/v1/tenants/{tenantId}/access-decisions", tenantId)
                        .header("Authorization", bearer(tokenFor(ownerId)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"permission":"ORDER_READ","requireReady":false}
                                """))
                .andExpect(status().isUnauthorized());

        // Wrong X-Service-Token -> 401
        mockMvc.perform(post("/internal/v1/tenants/{tenantId}/access-decisions", tenantId)
                        .header("Authorization", bearer(tokenFor(ownerId)))
                        .header("X-Service-Token", "wrong-secret")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"permission":"ORDER_READ","requireReady":false}
                                """))
                .andExpect(status().isUnauthorized());

        // Valid X-Service-Token without user JWT -> 401
        mockMvc.perform(post("/internal/v1/tenants/{tenantId}/access-decisions", tenantId)
                        .header("X-Service-Token", SERVICE_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"permission":"ORDER_READ","requireReady":false}
                                """))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void evaluatesReadinessMembershipsRolesEntitlementsAndTenantStatus() throws Exception {
        UUID ownerId = UUID.randomUUID();
        UUID tenantId = createTenant(ownerId, "FREE");

        // Initially PENDING provisioning -> TENANT_NOT_READY when requireReady=true
        mockMvc.perform(post("/internal/v1/tenants/{tenantId}/access-decisions", tenantId)
                        .header("Authorization", bearer(tokenFor(ownerId)))
                        .header("X-Service-Token", SERVICE_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"permission":"ORDER_READ","requireReady":true}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.authorized").value(false))
                .andExpect(jsonPath("$.provisioningStatus").value("PENDING"))
                .andExpect(jsonPath("$.decisionReason").value("TENANT_NOT_READY"));

        // Mark tenant provisioning READY
        jdbcTemplate.update(
                "UPDATE tenant_service.tenant_provisioning SET status = 'READY', completed_at = CURRENT_TIMESTAMP WHERE tenant_id = ?",
                tenantId);

        // OWNER authorized for ORDER_CREATE with orders.create entitlement
        mockMvc.perform(post("/internal/v1/tenants/{tenantId}/access-decisions", tenantId)
                        .header("Authorization", bearer(tokenFor(ownerId)))
                        .header("X-Service-Token", SERVICE_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"permission":"ORDER_CREATE","requiredEntitlement":"orders.create","requireReady":true}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.authorized").value(true))
                .andExpect(jsonPath("$.role").value("OWNER"))
                .andExpect(jsonPath("$.provisioningStatus").value("READY"))
                .andExpect(jsonPath("$.decisionReason").value("AUTHORIZED"));

        // FREE plan has orders.export=false -> FEATURE_NOT_ENTITLED
        mockMvc.perform(post("/internal/v1/tenants/{tenantId}/access-decisions", tenantId)
                        .header("Authorization", bearer(tokenFor(ownerId)))
                        .header("X-Service-Token", SERVICE_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"permission":"ORDER_READ","requiredEntitlement":"orders.export","requireReady":true}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.authorized").value(false))
                .andExpect(jsonPath("$.decisionReason").value("FEATURE_NOT_ENTITLED"));

        // Non-member -> MEMBERSHIP_NOT_FOUND
        UUID outsiderId = UUID.randomUUID();
        mockMvc.perform(post("/internal/v1/tenants/{tenantId}/access-decisions", tenantId)
                        .header("Authorization", bearer(tokenFor(outsiderId)))
                        .header("X-Service-Token", SERVICE_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"permission":"ORDER_READ","requireReady":true}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.authorized").value(false))
                .andExpect(jsonPath("$.decisionReason").value("MEMBERSHIP_NOT_FOUND"));

        // Unknown tenant -> TENANT_NOT_FOUND
        mockMvc.perform(post("/internal/v1/tenants/{tenantId}/access-decisions", UUID.randomUUID())
                        .header("Authorization", bearer(tokenFor(ownerId)))
                        .header("X-Service-Token", SERVICE_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"permission":"ORDER_READ","requireReady":true}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.authorized").value(false))
                .andExpect(jsonPath("$.decisionReason").value("TENANT_NOT_FOUND"));

        // Add VIEWER and MANAGER members
        UUID viewerId = UUID.randomUUID();
        insertMembership(tenantId, viewerId, "VIEWER", "ACTIVE");
        UUID managerId = UUID.randomUUID();
        insertMembership(tenantId, managerId, "MANAGER", "ACTIVE");

        // VIEWER can ORDER_READ, denied ORDER_CREATE (INSUFFICIENT_PERMISSION)
        mockMvc.perform(post("/internal/v1/tenants/{tenantId}/access-decisions", tenantId)
                        .header("Authorization", bearer(tokenFor(viewerId)))
                        .header("X-Service-Token", SERVICE_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"permission":"ORDER_READ","requireReady":true}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.authorized").value(true))
                .andExpect(jsonPath("$.role").value("VIEWER"));

        mockMvc.perform(post("/internal/v1/tenants/{tenantId}/access-decisions", tenantId)
                        .header("Authorization", bearer(tokenFor(viewerId)))
                        .header("X-Service-Token", SERVICE_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"permission":"ORDER_CREATE","requireReady":true}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.authorized").value(false))
                .andExpect(jsonPath("$.decisionReason").value("INSUFFICIENT_PERMISSION"));

        // MANAGER allowed ORDER_CANCEL
        mockMvc.perform(post("/internal/v1/tenants/{tenantId}/access-decisions", tenantId)
                        .header("Authorization", bearer(tokenFor(managerId)))
                        .header("X-Service-Token", SERVICE_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"permission":"ORDER_CANCEL","requireReady":true}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.authorized").value(true))
                .andExpect(jsonPath("$.role").value("MANAGER"));

        // Immediate revocation check: suspend MANAGER membership -> next request immediately denied (no caching!)
        jdbcTemplate.update(
                "UPDATE tenant_service.tenant_memberships SET status = 'SUSPENDED' WHERE tenant_id = ? AND user_id = ?",
                tenantId, managerId);

        mockMvc.perform(post("/internal/v1/tenants/{tenantId}/access-decisions", tenantId)
                        .header("Authorization", bearer(tokenFor(managerId)))
                        .header("X-Service-Token", SERVICE_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"permission":"ORDER_READ","requireReady":true}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.authorized").value(false))
                .andExpect(jsonPath("$.decisionReason").value("MEMBERSHIP_INACTIVE"));

        // Suspend tenant -> TENANT_SUSPENDED
        jdbcTemplate.update("UPDATE tenant_service.tenants SET status = 'SUSPENDED' WHERE id = ?", tenantId);
        mockMvc.perform(post("/internal/v1/tenants/{tenantId}/access-decisions", tenantId)
                        .header("Authorization", bearer(tokenFor(ownerId)))
                        .header("X-Service-Token", SERVICE_TOKEN)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"permission":"ORDER_READ","requireReady":true}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.authorized").value(false))
                .andExpect(jsonPath("$.decisionReason").value("TENANT_SUSPENDED"));
    }

    @Test
    void tenantManagementAndReadinessApisExposeProvisioningAndCurrentMembership() throws Exception {
        UUID ownerId = UUID.randomUUID();
        UUID tenantId = createTenant(ownerId, "FREE");

        // Detail endpoint includes provisioning.status
        mockMvc.perform(get("/api/v1/tenants/{tenantId}", tenantId)
                        .header("Authorization", bearer(tokenFor(ownerId))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.provisioning.status").value("PENDING"))
                .andExpect(jsonPath("$.subscription.status").value("ACTIVE"));

        // Dedicated provisioning and subscription endpoints
        mockMvc.perform(get("/api/v1/tenants/{tenantId}/provisioning", tenantId)
                        .header("Authorization", bearer(tokenFor(ownerId))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PENDING"));

        mockMvc.perform(get("/api/v1/tenants/{tenantId}/subscription", tenantId)
                        .header("Authorization", bearer(tokenFor(ownerId))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.planCode").value("FREE"));

        // Current membership endpoint returns role + effective permissions
        UUID viewerId = UUID.randomUUID();
        insertMembership(tenantId, viewerId, "VIEWER", "ACTIVE");

        mockMvc.perform(get("/api/v1/tenants/{tenantId}/memberships/me", tenantId)
                        .header("Authorization", bearer(tokenFor(viewerId))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.role").value("VIEWER"))
                .andExpect(jsonPath("$.userId").value(viewerId.toString()))
                .andExpect(jsonPath("$.permissions.length()").value(3));

        // VIEWER cannot update tenant metadata (403)
        mockMvc.perform(patch("/api/v1/tenants/{tenantId}", tenantId)
                        .header("Authorization", bearer(tokenFor(viewerId)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Unauthorized Update\"}"))
                .andExpect(status().isForbidden());
    }

    private UUID createTenant(UUID ownerId, String planCode) throws Exception {
        String slug = "access-ctrl-" + UUID.randomUUID().toString().substring(0, 8);
        mockMvc.perform(post("/api/v1/tenants")
                        .header("Authorization", bearer(tokenFor(ownerId)))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"Access Ctrl Tenant","slug":"%s","subscriptionPlanCode":"%s"}
                                """.formatted(slug, planCode)))
                .andExpect(status().isCreated());
        return jdbcTemplate.queryForObject(
                "SELECT id FROM tenant_service.tenants WHERE slug = ?", UUID.class, slug);
    }

    private void insertMembership(UUID tenantId, UUID userId, String role, String status) {
        jdbcTemplate.update("""
                INSERT INTO tenant_service.tenant_memberships
                    (id, tenant_id, user_id, role, status, is_owner, joined_at, created_at, updated_at)
                VALUES (?, ?, ?, ?, ?, FALSE, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP, CURRENT_TIMESTAMP)
                """, UUID.randomUUID(), tenantId, userId, role, status);
    }

    private String tokenFor(UUID userId) {
        Instant now = Instant.now();
        return jwtEncoder.encode(JwtEncoderParameters.from(
                JwsHeader.with(SignatureAlgorithm.RS256).keyId(KEY_ID).build(),
                JwtClaimsSet.builder()
                        .issuer(ISSUER)
                        .audience(List.of(AUDIENCE))
                        .subject(userId.toString())
                        .claim("global_user_id", userId.toString())
                        .issuedAt(now)
                        .notBefore(now)
                        .expiresAt(now.plusSeconds(300))
                        .claim("email", "user@example.com")
                        .build())).getTokenValue();
    }

    private static String bearer(String token) {
        return "Bearer " + token;
    }

    private static KeyPair generateKeyPair() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            return generator.generateKeyPair();
        } catch (Exception exception) {
            throw new ExceptionInInitializerError(exception);
        }
    }

    private static HttpServer startJwksServer() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            String jwks = new JWKSet(new RSAKey.Builder(
                    (java.security.interfaces.RSAPublicKey) SIGNING_KEY.getPublic())
                    .keyID(KEY_ID)
                    .build()).toString();
            server.createContext("/.well-known/jwks.json", exchange -> {
                byte[] body = jwks.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, body.length);
                try (var output = exchange.getResponseBody()) {
                    output.write(body);
                } catch (IOException exception) {
                    throw new IllegalStateException(exception);
                }
            });
            server.start();
            return server;
        } catch (IOException exception) {
            throw new ExceptionInInitializerError(exception);
        }
    }

    @TestConfiguration
    static class JwtTestConfig {
        @Bean
        JwtEncoder jwtEncoder() {
            RSAKey signingJwk = new RSAKey.Builder(
                    (java.security.interfaces.RSAPublicKey) SIGNING_KEY.getPublic())
                    .privateKey((java.security.interfaces.RSAPrivateKey) SIGNING_KEY.getPrivate())
                    .keyID(KEY_ID)
                    .build();
            JWKSource<SecurityContext> jwkSource = new ImmutableJWKSet<>(new JWKSet(signingJwk));
            return new org.springframework.security.oauth2.jwt.NimbusJwtEncoder(jwkSource);
        }
    }
}
