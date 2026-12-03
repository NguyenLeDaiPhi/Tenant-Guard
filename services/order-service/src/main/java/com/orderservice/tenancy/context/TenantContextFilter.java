package com.orderservice.tenancy.context;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * Servlet filter that guarantees {@link TenantContext} is always cleared after
 * each HTTP request, preventing tenant context from leaking across pooled threads.
 *
 * <h2>Design Rationale</h2>
 * <p>In this foundation phase the filter does <em>not</em> set the tenant context
 * from an incoming header. Setting the context is a privileged operation that must
 * happen only after the global identity has been authenticated (JWT validated) and
 * the user's tenant membership has been confirmed by Tenant Service. Those steps
 * happen later in the request pipeline — not in a generic pre-authentication filter.
 *
 * <p>What this filter does instead:
 * <ol>
 *   <li>Calls {@link FilterChain#doFilter} to proceed through the full filter chain.</li>
 *   <li>In a {@code finally} block, calls {@link TenantContext#clear()} unconditionally
 *       so that whatever the downstream processing set (or did not set) is removed
 *       before the thread returns to the pool.</li>
 * </ol>
 *
 * <p>This provides a defence-in-depth guarantee: even if downstream code forgets to
 * clear the context, or an exception path skips cleanup, this filter ensures the
 * ThreadLocal is purged.
 *
 * <h2>Thread safety</h2>
 * <p>{@link TenantContext} uses a {@link ThreadLocal}. The {@code try/finally}
 * pattern here makes cleanup deterministic regardless of response status, exceptions,
 * or async dispatch.
 */
@Component
public class TenantContextFilter extends OncePerRequestFilter {

    private static final Logger log = LoggerFactory.getLogger(TenantContextFilter.class);

    @Override
    protected void doFilterInternal(HttpServletRequest request,
                                    HttpServletResponse response,
                                    FilterChain filterChain) throws ServletException, IOException {
        try {
            filterChain.doFilter(request, response);
        } finally {
            // Always clear the tenant context — prevents leakage across pooled threads.
            // This runs even if an exception propagates through the filter chain.
            if (TenantContext.hasContext()) {
                log.debug("Clearing tenant context for thread '{}' after request [{} {}]",
                        Thread.currentThread().getName(),
                        request.getMethod(),
                        request.getRequestURI());
            }
            TenantContext.clear();
        }
    }
}
