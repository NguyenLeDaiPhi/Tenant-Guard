package com.orderservice.tenancy.provisioning;

import com.orderservice.shared.ApiError;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.UUID;

/**
 * Internal REST controller for tenant schema provisioning operations.
 */
@RestController
@RequestMapping("/internal/provisioning/tenants")
@PreAuthorize("hasRole('INTERNAL_SERVICE')")
public class InternalProvisioningController {

    private static final Logger log = LoggerFactory.getLogger(InternalProvisioningController.class);

    private final TenantProvisioningService provisioningService;

    public InternalProvisioningController(TenantProvisioningService provisioningService) {
        this.provisioningService = provisioningService;
    }

    @PostMapping
    public ResponseEntity<?> provision(@RequestBody ProvisioningRequestBody requestBody) {
        if (requestBody == null) {
            return ResponseEntity.badRequest()
                    .body(ApiError.of("INVALID_REQUEST_BODY", "Request body is required."));
        }

        UUID tenantId;
        try {
            tenantId = parseUuid(requestBody.tenantId(), "tenantId");
        } catch (IllegalArgumentException ex) {
            log.warn("Invalid tenantId in provisioning request: {}", requestBody.tenantId());
            return ResponseEntity.badRequest()
                    .body(ApiError.of("INVALID_TENANT_ID", ex.getMessage()));
        }

        if (requestBody.provisioningRequestId() == null
                || requestBody.provisioningRequestId().isBlank()) {
            return ResponseEntity.badRequest()
                    .body(ApiError.of("MISSING_REQUEST_ID",
                            "provisioningRequestId must not be blank."));
        }

        log.info("Provisioning request: tenantId={}, requestId={}",
                tenantId, requestBody.provisioningRequestId());

        try {
            ProvisioningRequest request = new ProvisioningRequest(
                    tenantId, requestBody.provisioningRequestId()); 
            ProvisioningResult result = provisioningService.provision(request);
            return ResponseEntity.ok(result);

        } catch (TenantProvisioningException ex) {
            if (ex.isConflict()) {
                log.warn("Provisioning conflict for tenantId={}: {}", tenantId, ex.getMessage());
                return ResponseEntity.status(HttpStatus.CONFLICT)
                        .body(ApiError.of(ex.getTenantId(), ex.getProvisioningStatus(), ex.getErrorCode(), ex.getMessage()));
            }
            log.warn("Provisioning error for tenantId={}: {}", tenantId, ex.getMessage());
            return ResponseEntity.badRequest()
                    .body(ApiError.of(ex.getTenantId(), ex.getProvisioningStatus(), ex.getErrorCode(), ex.getMessage()));

        } catch (Exception ex) {
            log.error("Unexpected provisioning error for tenantId={}", tenantId, ex);
            return ResponseEntity.internalServerError()
                    .body(ApiError.of("INTERNAL_ERROR",
                            "An unexpected error occurred during provisioning. Contact support."));
        }
    }

    @GetMapping("/{tenantId}")
    public ResponseEntity<?> getStatus(@PathVariable String tenantId) {
        UUID parsedTenantId;
        try {
            parsedTenantId = parseUuid(tenantId, "tenantId");
        } catch (IllegalArgumentException ex) {
            log.warn("Invalid tenantId path variable in status request: {}", tenantId);
            return ResponseEntity.badRequest()
                    .body(ApiError.of("INVALID_TENANT_ID", ex.getMessage()));
        }

        try {
            ProvisioningResult result = provisioningService.getStatus(parsedTenantId);
            return ResponseEntity.ok(result);
        } catch (TenantProvisioningException ex) {
            throw ex;
        } catch (Exception ex) {
            log.error("Unexpected error retrieving provisioning status for tenantId={}", parsedTenantId, ex);
            return ResponseEntity.internalServerError()
                    .body(ApiError.of("INTERNAL_ERROR",
                            "An unexpected error occurred. Contact support."));
        }
    }

    private static UUID parseUuid(String value, String fieldName) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(fieldName + " must not be blank.");
        }
        try {
            return UUID.fromString(value.trim());
        } catch (IllegalArgumentException ex) {
            throw new IllegalArgumentException(
                    fieldName + " must be a valid UUID (e.g. 7f8a1b2c-3d4e-5f60-8192-a3b4c5d6e7f8).");
        }
    }

    public record ProvisioningRequestBody(String tenantId, String provisioningRequestId) {}
}
