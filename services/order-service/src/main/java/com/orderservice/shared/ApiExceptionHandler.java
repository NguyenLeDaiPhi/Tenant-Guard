package com.orderservice.shared;

import com.orderservice.tenancy.authorization.TenantAuthorizationUnavailableException;
import com.orderservice.tenancy.authorization.TenantNotReadyException;
import com.orderservice.tenancy.provisioning.TenantProvisioningException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

/**
 * Global exception handler for the Order Service REST API.
 * <p>
 * Error details are intentionally kept generic for 5xx responses to avoid
 * leaking internal implementation details.
 */
@RestControllerAdvice
public class ApiExceptionHandler {

    // -------------------------------------------------------------------------
    // 400 Bad Request
    // -------------------------------------------------------------------------

    @ExceptionHandler(IllegalArgumentException.class)
    ResponseEntity<ApiError> illegalArgument(IllegalArgumentException ex) {
        return response(HttpStatus.BAD_REQUEST, "BAD_REQUEST", ex.getMessage());
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    ResponseEntity<ApiError> validationFailed() {
        return response(HttpStatus.BAD_REQUEST, "VALIDATION_FAILED", "Request validation failed.");
    }

    @ExceptionHandler(TenantProvisioningException.class)
    ResponseEntity<ApiError> tenantProvisioning(TenantProvisioningException ex) {
        HttpStatus status = ex.isConflict() ? HttpStatus.CONFLICT : HttpStatus.BAD_REQUEST;
        return ResponseEntity.status(status)
                .body(ApiError.of(ex.getTenantId(), ex.getProvisioningStatus(), ex.getErrorCode(), ex.getMessage()));
    }

    // -------------------------------------------------------------------------
    // 401 / 403 / 409 / 503 Security & Tenancy Boundaries
    // -------------------------------------------------------------------------

    @ExceptionHandler(AuthenticationException.class)
    ResponseEntity<ApiError> unauthorized(AuthenticationException ex) {
        return response(HttpStatus.UNAUTHORIZED, "UNAUTHORIZED", "Authentication is required.");
    }

    @ExceptionHandler({SecurityException.class, AccessDeniedException.class})
    ResponseEntity<ApiError> forbidden(Exception ex) {
        String msg = (ex.getMessage() != null && !ex.getMessage().isBlank()) ? ex.getMessage() : "Access denied.";
        return response(HttpStatus.FORBIDDEN, "FORBIDDEN", msg);
    }

    @ExceptionHandler(TenantNotReadyException.class)
    ResponseEntity<ApiError> tenantNotReady(TenantNotReadyException ex) {
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(ApiError.of(null, ex.getProvisioningStatus(), "TENANT_NOT_READY", ex.getMessage()));
    }

    @ExceptionHandler(TenantAuthorizationUnavailableException.class)
    ResponseEntity<ApiError> authorizationUnavailable(TenantAuthorizationUnavailableException ex) {
        return response(HttpStatus.SERVICE_UNAVAILABLE, "AUTHORIZATION_UNAVAILABLE", ex.getMessage());
    }

    // -------------------------------------------------------------------------
    // 404 Not Found — RuntimeException whose message contains "not found"
    // -------------------------------------------------------------------------

    @ExceptionHandler(RuntimeException.class)
    ResponseEntity<ApiError> runtimeException(RuntimeException ex) {
        if (ex.getMessage() != null && ex.getMessage().toLowerCase().contains("not found")) {
            return response(HttpStatus.NOT_FOUND, "NOT_FOUND", "Resource not found.");
        }
        // Swallow all other unexpected runtime exceptions — never expose internals
        return response(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR",
                "An unexpected error occurred. Please contact support.");
    }

    // -------------------------------------------------------------------------
    // 500 Internal Server Error — catch-all
    // -------------------------------------------------------------------------

    @ExceptionHandler(Exception.class)
    ResponseEntity<ApiError> unhandled() {
        return response(HttpStatus.INTERNAL_SERVER_ERROR, "INTERNAL_ERROR",
                "An unexpected error occurred. Please contact support.");
    }

    // -------------------------------------------------------------------------
    // Helper
    // -------------------------------------------------------------------------

    private static ResponseEntity<ApiError> response(HttpStatus status, String errorCode, String message) {
        return ResponseEntity.status(status).body(ApiError.of(errorCode, message));
    }
}
