package com.orderservice.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.List;

/**
 * Filter that secures /internal/** endpoints using a shared Bearer secret.
 * <p>
 * Requests to paths under /internal/** must supply an Authorization header of
 * the form {@code Bearer <ORDER_INTERNAL_SECRET>}.  When the secret matches the
 * configured value, an authenticated context with the synthetic authority
 * {@code ROLE_INTERNAL_SERVICE} is established and the request is allowed
 * through.  Any mismatch or absent header results in an immediate 401
 * response — JWT validation is skipped entirely for /internal/** paths.
 */
public class InternalServiceAuthFilter extends OncePerRequestFilter {

    private static final String BEARER_PREFIX = "Bearer ";
    private static final String INTERNAL_PATH_PREFIX = "/internal/";
    private static final String ROLE_INTERNAL_SERVICE = "ROLE_INTERNAL_SERVICE";

    private final String internalSecret;

    public InternalServiceAuthFilter(OrderServiceProperties properties) {
        this.internalSecret = properties.internalSecret();
    }

    @Override
    protected boolean shouldNotFilter(HttpServletRequest request) {
        // This filter only applies to /internal/** paths
        String path = request.getRequestURI();
        return !path.startsWith(INTERNAL_PATH_PREFIX) && !path.equals("/internal");
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {

        String authHeader = request.getHeader(HttpHeaders.AUTHORIZATION);

        if (authHeader == null || !authHeader.startsWith(BEARER_PREFIX)) {
            rejectUnauthorized(response, "Missing or malformed Authorization header for internal endpoint");
            return;
        }

        String providedSecret = authHeader.substring(BEARER_PREFIX.length());

        // Reject if the configured secret is blank (not configured) or the value doesn't match
        if (internalSecret.isBlank() || !internalSecret.equals(providedSecret)) {
            rejectUnauthorized(response, "Invalid internal service secret");
            return;
        }

        // Secret is valid — set an authenticated context with ROLE_INTERNAL_SERVICE
        UsernamePasswordAuthenticationToken authentication = new UsernamePasswordAuthenticationToken(
                "internal-service",
                null,
                List.of(new SimpleGrantedAuthority(ROLE_INTERNAL_SERVICE))
        );
        SecurityContextHolder.getContext().setAuthentication(authentication);

        filterChain.doFilter(request, response);
    }

    private void rejectUnauthorized(HttpServletResponse response, String reason) throws IOException {
        SecurityContextHolder.clearContext();
        response.setStatus(HttpStatus.UNAUTHORIZED.value());
        response.setContentType(MediaType.APPLICATION_JSON_VALUE);
        response.getWriter().write(
                "{\"errorCode\":\"UNAUTHORIZED\",\"message\":\"" + reason + "\",\"timestamp\":\"" +
                java.time.Instant.now() + "\"}"
        );
    }
}
