package com.tenant.service.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;

/**
 * Authenticates service-to-service callers on {@code /internal/**} endpoints using
 * {@code X-Service-Token}, while intentionally leaving {@link SecurityContextHolder}
 * untouched so Spring Security's JWT resource server filter validates the forwarded
 * end-user RS256 JWT in {@code Authorization: Bearer <jwt>}.
 */
public class InternalServiceAuthFilter extends OncePerRequestFilter {

    public static final String SERVICE_TOKEN_HEADER = "X-Service-Token";
    public static final String INTERNAL_SERVICE_ATTR =
            InternalServiceAuthFilter.class.getName() + ".AUTHENTICATED";

    private static final String INTERNAL_PREFIX = "/internal/";

    private final byte[] expectedTokenBytes;

    public InternalServiceAuthFilter(TenantInternalSecurityProperties properties) {
        String token = properties != null ? properties.serviceToken() : "";
        this.expectedTokenBytes = token != null ? token.getBytes(StandardCharsets.UTF_8) : new byte[0];
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        String path = request.getRequestURI();
        return !path.startsWith(INTERNAL_PREFIX) && !path.equals("/internal");
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain) throws ServletException, IOException {

        String provided = request.getHeader(SERVICE_TOKEN_HEADER);
        if (expectedTokenBytes.length == 0 || provided == null || provided.isBlank()) {
            rejectUnauthorized(response, "Missing or unconfigured service authentication token.");
            return;
        }

        byte[] providedBytes = provided.getBytes(StandardCharsets.UTF_8);
        if (!MessageDigest.isEqual(expectedTokenBytes, providedBytes)) {
            rejectUnauthorized(response, "Invalid service authentication token.");
            return;
        }

        request.setAttribute(INTERNAL_SERVICE_ATTR, Boolean.TRUE);
        filterChain.doFilter(request, response);
    }

    private static void rejectUnauthorized(HttpServletResponse response, String message) throws IOException {
        SecurityContextHolder.clearContext();
        response.setStatus(HttpStatus.UNAUTHORIZED.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getWriter().write(
                "{\"message\":\"" + message + "\",\"timestamp\":\"" + Instant.now() + "\"}");
    }
}
