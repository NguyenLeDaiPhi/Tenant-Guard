package com.orderservice.tenancy.authorization;

import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.ImmutableJWKSet;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.proc.SecurityContext;
import com.orderservice.tenancy.context.TenantContext;
import com.orderservice.tenancy.provisioning.ProvisioningRequest;
import com.orderservice.tenancy.provisioning.TenantProvisioningService;
import com.orderservice.tenancy.routing.TenantSchemaRouter;
import com.orderservice.tenancy.routing.TenantScopedOperationExecutor;
import com.orderservice.test.OrderServiceTestContainerBase;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import javax.sql.DataSource;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Import({TenantAccessIntegrationTest.TestSecurityAndEndpointConfig.class})
class TenantAccessIntegrationTest extends OrderServiceTestContainerBase {

    private static final String ISSUER = "http://localhost:8081";
    private static final String AUDIENCE = "tenantguard-api";
    private static final String KEY_ID = "order-access-test";
    private static final String SERVICE_TOKEN = "test-tenant-internal-token-min-32-chars";
    private static final KeyPair SIGNING_KEY = generateKeyPair();
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private static final HttpServer JWKS_SERVER = startJwksServer();
    private static final Map<String, StubDecision> STUB_DECISIONS = new ConcurrentHashMap<>();
    private static final AtomicBoolean SIMULATE_TENANT_SERVICE_OUTAGE = new AtomicBoolean(false);
    private static final AtomicInteger TENANT_SERVICE_CALL_COUNT = new AtomicInteger(0);
    private static final List<String> CAPTURED_HEADERS_AND_BODIES =
            java.util.Collections.synchronizedList(new ArrayList<>());
    private static final HttpServer TENANT_SERVICE_STUB = startTenantServiceStub();

    private record StubDecision(int httpStatus, boolean authorized, String role, String provisioningStatus, String reason) {}

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private JwtEncoder jwtEncoder;

    @Autowired
    private TenantProvisioningService provisioningService;

    @Autowired
    private TenantSchemaRouter schemaRouter;

    @MockitoSpyBean
    private TenantSchemaRouter spiedSchemaRouter;

    @Autowired
    private DataSource dataSource;

    private UUID tenant1;
    private UUID tenant2;
    private UUID order1Id;
    private UUID order2Id;

    @DynamicPropertySource
    static void configureAuthProperties(DynamicPropertyRegistry registry) {
        registry.add("auth.jwt.issuer", () -> ISSUER);
        registry.add("auth.jwt.audience", () -> AUDIENCE);
        registry.add("auth.jwt.jwk-set-uri",
                () -> "http://127.0.0.1:" + JWKS_SERVER.getAddress().getPort() + "/.well-known/jwks.json");
        registry.add("tenant.service.base-url",
                () -> "http://127.0.0.1:" + TENANT_SERVICE_STUB.getAddress().getPort());
        registry.add("tenant.service.internal-service-token", () -> SERVICE_TOKEN);
    }

    @BeforeEach
    void setUpTenants() throws Exception {
        STUB_DECISIONS.clear();
        SIMULATE_TENANT_SERVICE_OUTAGE.set(false);
        TENANT_SERVICE_CALL_COUNT.set(0);
        CAPTURED_HEADERS_AND_BODIES.clear();
        clearInvocations(spiedSchemaRouter);

        tenant1 = UUID.randomUUID();
        tenant2 = UUID.randomUUID();
        order1Id = UUID.randomUUID();
        order2Id = UUID.randomUUID();

        provisioningService.provision(new ProvisioningRequest(tenant1, UUID.randomUUID().toString()));
        provisioningService.provision(new ProvisioningRequest(tenant2, UUID.randomUUID().toString()));

        insertOrder(tenant1, order1Id, "ORD-T1-001");
        insertOrder(tenant2, order2Id, "ORD-T2-002");
        clearInvocations(spiedSchemaRouter);
    }

    @Test
    void rejectsInvalidJwtBeforeCallingTenantServiceOrSchemaRouter() throws Exception {
        mockMvc.perform(get("/api/v1/test-tenants/{tenantId}/orders/{orderId}", tenant1, order1Id))
                .andExpect(status().isUnauthorized());

        mockMvc.perform(get("/api/v1/test-tenants/{tenantId}/orders/{orderId}", tenant1, order1Id)
                        .header("Authorization", "Bearer malformed.jwt.token"))
                .andExpect(status().isUnauthorized());

        assertThat(TENANT_SERVICE_CALL_COUNT.get()).isZero();
        verify(spiedSchemaRouter, never()).setTenantSchema(any(), any());
        assertThat(TenantContext.hasContext()).isFalse();
    }

    @Test
    void authorizedRequestForwardsJwtAndServiceTokenAndRoutesToCorrectTenantSchema() throws Exception {
        UUID user1 = UUID.randomUUID();
        STUB_DECISIONS.put(key(tenant1, user1, "ORDER_READ"),
                new StubDecision(200, true, "MEMBER", "READY", "AUTHORIZED"));

        String jwt = tokenFor(user1);
        mockMvc.perform(get("/api/v1/test-tenants/{tenantId}/orders/{orderId}", tenant1, order1Id)
                        .header("Authorization", "Bearer " + jwt))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.reference").value("ORD-T1-001"));

        verify(spiedSchemaRouter).setTenantSchema(eq(tenant1), any(Connection.class));
        assertThat(TenantContext.hasContext()).isFalse();
        assertThat(CAPTURED_HEADERS_AND_BODIES).hasSize(1);
        assertThat(CAPTURED_HEADERS_AND_BODIES.getFirst())
                .contains("serviceToken=" + SERVICE_TOKEN)
                .contains("authHeaderPresent=true")
                .contains("bodyHasUserId=false");
    }

    @Test
    void crossTenantAccessAndGuessedOrderIdAreDeniedBeforeSchemaResolution() throws Exception {
        UUID user1 = UUID.randomUUID();
        STUB_DECISIONS.put(key(tenant1, user1, "ORDER_READ"),
                new StubDecision(200, true, "MEMBER", "READY", "AUTHORIZED"));
        STUB_DECISIONS.put(key(tenant2, user1, "ORDER_READ"),
                new StubDecision(200, false, null, "READY", "MEMBERSHIP_NOT_FOUND"));

        String jwt = tokenFor(user1);
        // User1 guesses Tenant2's UUID and Tenant2's real order2Id
        mockMvc.perform(get("/api/v1/test-tenants/{tenantId}/orders/{orderId}", tenant2, order2Id)
                        .header("Authorization", "Bearer " + jwt))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.message").value("Tenant access denied."));

        // User1 authorized on Tenant1 guesses Tenant2's order2Id inside Tenant1 schema -> 404 (isolated schema!)
        mockMvc.perform(get("/api/v1/test-tenants/{tenantId}/orders/{orderId}", tenant1, order2Id)
                        .header("Authorization", "Bearer " + jwt))
                .andExpect(status().isNotFound());

        verify(spiedSchemaRouter, never()).setTenantSchema(eq(tenant2), any(Connection.class));
        assertThat(TenantContext.hasContext()).isFalse();
    }

    @Test
    void deniesUnreadyUnentitledSuspendedAndUnavailableTenantsBeforeSchemaResolution() throws Exception {
        UUID user = UUID.randomUUID();
        String jwt = tokenFor(user);

        STUB_DECISIONS.put(key(tenant1, user, "ORDER_READ"),
                new StubDecision(200, false, "OWNER", "PENDING", "TENANT_NOT_READY"));
        mockMvc.perform(get("/api/v1/test-tenants/{tenantId}/orders/{orderId}", tenant1, order1Id)
                        .header("Authorization", "Bearer " + jwt))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.errorCode").value("TENANT_NOT_READY"));

        STUB_DECISIONS.put(key(tenant1, user, "ORDER_READ"),
                new StubDecision(200, false, "OWNER", "READY", "FEATURE_NOT_ENTITLED"));
        mockMvc.perform(get("/api/v1/test-tenants/{tenantId}/orders/{orderId}", tenant1, order1Id)
                        .header("Authorization", "Bearer " + jwt)
                        .param("entitlement", "orders.export"))
                .andExpect(status().isForbidden());

        STUB_DECISIONS.put(key(tenant1, user, "ORDER_READ"),
                new StubDecision(200, false, null, "READY", "TENANT_SUSPENDED"));
        mockMvc.perform(get("/api/v1/test-tenants/{tenantId}/orders/{orderId}", tenant1, order1Id)
                        .header("Authorization", "Bearer " + jwt))
                .andExpect(status().isForbidden());

        SIMULATE_TENANT_SERVICE_OUTAGE.set(true);
        mockMvc.perform(get("/api/v1/test-tenants/{tenantId}/orders/{orderId}", tenant1, order1Id)
                        .header("Authorization", "Bearer " + jwt))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.errorCode").value("AUTHORIZATION_UNAVAILABLE"));

        verify(spiedSchemaRouter, never()).setTenantSchema(any(), any());
        assertThat(TenantContext.hasContext()).isFalse();
    }

    @Test
    void clearsTenantContextWhenExceptionOccursInsideTenantWork() throws Exception {
        UUID user = UUID.randomUUID();
        STUB_DECISIONS.put(key(tenant1, user, "ORDER_READ"),
                new StubDecision(200, true, "OWNER", "READY", "AUTHORIZED"));

        mockMvc.perform(get("/api/v1/test-tenants/{tenantId}/orders/explode", tenant1)
                        .header("Authorization", "Bearer " + tokenFor(user)))
                .andExpect(status().isInternalServerError());

        assertThat(TenantContext.hasContext()).isFalse();
    }

    @Test
    void concurrentRequestsAcrossTenantsMaintainStrictIsolation() throws Exception {
        UUID user1 = UUID.randomUUID();
        UUID user2 = UUID.randomUUID();
        STUB_DECISIONS.put(key(tenant1, user1, "ORDER_READ"),
                new StubDecision(200, true, "OWNER", "READY", "AUTHORIZED"));
        STUB_DECISIONS.put(key(tenant2, user2, "ORDER_READ"),
                new StubDecision(200, true, "OWNER", "READY", "AUTHORIZED"));

        String jwt1 = tokenFor(user1);
        String jwt2 = tokenFor(user2);

        var executor = Executors.newFixedThreadPool(4);
        CountDownLatch start = new CountDownLatch(1);
        List<Callable<Integer>> tasks = List.of(
                () -> callOrder(start, tenant1, order1Id, jwt1),
                () -> callOrder(start, tenant2, order2Id, jwt2),
                () -> callOrder(start, tenant2, order2Id, jwt1),
                () -> callOrder(start, tenant1, order1Id, jwt2)
        );

        List<Future<Integer>> futures = tasks.stream().map(executor::submit).toList();
        start.countDown();
        List<Integer> statuses = new ArrayList<>();
        for (Future<Integer> future : futures) {
            statuses.add(future.get());
        }
        executor.shutdown();

        assertThat(statuses).containsExactly(200, 200, 403, 403);
        assertThat(TenantContext.hasContext()).isFalse();
    }

    private int callOrder(CountDownLatch start, UUID tenantId, UUID orderId, String jwt) throws Exception {
        start.await();
        return mockMvc.perform(get("/api/v1/test-tenants/{tenantId}/orders/{orderId}", tenantId, orderId)
                        .header("Authorization", "Bearer " + jwt))
                .andReturn()
                .getResponse()
                .getStatus();
    }

    private void insertOrder(UUID tenantId, UUID orderId, String reference) throws Exception {
        try (Connection conn = dataSource.getConnection()) {
            conn.setAutoCommit(false);
            try {
                schemaRouter.setTenantSchema(tenantId, conn);
                try (PreparedStatement ps = conn.prepareStatement(
                        "INSERT INTO orders (id, reference, status, created_at, updated_at) VALUES (?, ?, 'CONFIRMED', ?, ?)")) {
                    Timestamp now = Timestamp.from(Instant.now());
                    ps.setObject(1, orderId);
                    ps.setString(2, reference);
                    ps.setTimestamp(3, now);
                    ps.setTimestamp(4, now);
                    ps.executeUpdate();
                }
                conn.commit();
            } catch (Exception ex) {
                conn.rollback();
                throw ex;
            }
        }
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
                        .claim("email", "order-test@example.com")
                        .build())).getTokenValue();
    }

    private static String key(UUID tenantId, UUID userId, String permission) {
        return tenantId + "|" + userId + "|" + permission;
    }

    private static KeyPair generateKeyPair() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            return generator.generateKeyPair();
        } catch (Exception ex) {
            throw new ExceptionInInitializerError(ex);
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
                try (var out = exchange.getResponseBody()) {
                    out.write(body);
                }
            });
            server.start();
            return server;
        } catch (IOException ex) {
            throw new ExceptionInInitializerError(ex);
        }
    }

    private static HttpServer startTenantServiceStub() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/internal/v1/tenants/", exchange -> {
                TENANT_SERVICE_CALL_COUNT.incrementAndGet();
                if (SIMULATE_TENANT_SERVICE_OUTAGE.get()) {
                    byte[] err = "{\"message\":\"Service unavailable\"}".getBytes(StandardCharsets.UTF_8);
                    exchange.getResponseHeaders().set("Content-Type", "application/json");
                    exchange.sendResponseHeaders(503, err.length);
                    try (var out = exchange.getResponseBody()) {
                        out.write(err);
                    }
                    return;
                }

                String serviceToken = exchange.getRequestHeaders().getFirst("X-Service-Token");
                String authHeader = exchange.getRequestHeaders().getFirst("Authorization");
                String rawBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);

                if (!SERVICE_TOKEN.equals(serviceToken) || authHeader == null || !authHeader.startsWith("Bearer ")) {
                    exchange.sendResponseHeaders(401, -1);
                    exchange.close();
                    return;
                }

                String path = exchange.getRequestURI().getPath();
                String tenantStr = path.substring("/internal/v1/tenants/".length(), path.indexOf("/access-decisions"));
                UUID tenantId = UUID.fromString(tenantStr);

                // Extract sub from forwarded JWT payload (unsigned decode only in stub; real Tenant Service validates RS256)
                String jwtToken = authHeader.substring("Bearer ".length());
                String[] parts = jwtToken.split("\\.");
                String claimsJson = new String(java.util.Base64.getUrlDecoder().decode(parts[1]), StandardCharsets.UTF_8);
                JsonNode claimsNode = OBJECT_MAPPER.readTree(claimsJson);
                UUID userId = UUID.fromString(claimsNode.get("sub").asString());

                JsonNode reqNode = OBJECT_MAPPER.readTree(rawBody);
                String permission = reqNode.get("permission").asString();
                boolean bodyHasUserId = reqNode.has("userId");
                CAPTURED_HEADERS_AND_BODIES.add("serviceToken=" + serviceToken
                        + ",authHeaderPresent=true,bodyHasUserId=" + bodyHasUserId);

                StubDecision stub = STUB_DECISIONS.getOrDefault(
                        key(tenantId, userId, permission),
                        new StubDecision(200, false, null, "READY", "MEMBERSHIP_NOT_FOUND"));

                String respJson = """
                        {
                          "authorized": %s,
                          "tenantId": "%s",
                          "userId": "%s",
                          "role": %s,
                          "permissions": [],
                          "provisioningStatus": %s,
                          "decisionReason": "%s",
                          "message": "Decision evaluated"
                        }
                        """.formatted(
                        stub.authorized(),
                        tenantId,
                        userId,
                        stub.role() != null ? "\"" + stub.role() + "\"" : "null",
                        stub.provisioningStatus() != null ? "\"" + stub.provisioningStatus() + "\"" : "null",
                        stub.reason());

                byte[] bytes = respJson.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(stub.httpStatus(), bytes.length);
                try (var out = exchange.getResponseBody()) {
                    out.write(bytes);
                }
            });
            server.start();
            return server;
        } catch (IOException ex) {
            throw new ExceptionInInitializerError(ex);
        }
    }

    @TestConfiguration
    static class TestSecurityAndEndpointConfig {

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

        @RestController
        static class GuardedTenantTestController {

            private final TenantScopedOperationExecutor executor;

            GuardedTenantTestController(TenantScopedOperationExecutor executor) {
                this.executor = executor;
            }

            @GetMapping("/api/v1/test-tenants/{tenantId}/orders/{orderId}")
            Map<String, Object> readOrder(
                    @PathVariable UUID tenantId,
                    @PathVariable UUID orderId,
                    @RequestParam(required = false) String entitlement) {
                return executor.executeInTenantSchema(
                        tenantId, "ORDER_READ", entitlement, true,
                        (connection, decision) -> {
                            try (PreparedStatement ps = connection.prepareStatement(
                                    "SELECT reference FROM orders WHERE id = ?")) {
                                ps.setObject(1, orderId);
                                try (ResultSet rs = ps.executeQuery()) {
                                    if (!rs.next()) {
                                        throw new RuntimeException("Order not found");
                                    }
                                    return Map.of(
                                            "orderId", orderId.toString(),
                                            "reference", rs.getString("reference"),
                                            "role", decision.role());
                                }
                            }
                        });
            }

            @GetMapping("/api/v1/test-tenants/{tenantId}/orders/explode")
            void explode(@PathVariable UUID tenantId) {
                executor.executeInTenantSchema(
                        tenantId, "ORDER_READ", null, true,
                        (connection, decision) -> {
                            throw new IllegalStateException("Simulated business failure");
                        });
            }
        }
    }
}
