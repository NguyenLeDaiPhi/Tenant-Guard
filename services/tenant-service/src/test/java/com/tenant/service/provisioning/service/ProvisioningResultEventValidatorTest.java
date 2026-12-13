package com.tenant.service.provisioning.service;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ProvisioningResultEventValidatorTest {

    private final ProvisioningResultEventValidator validator =
            new ProvisioningResultEventValidator(JsonMapper.builder().build());

    @Test
    void parsesValidCompletionAndFailureEvents() {
        UUID eventId = UUID.randomUUID();
        UUID tenantId = UUID.randomUUID();
        UUID requestId = UUID.randomUUID();

        String completedJson = """
                {
                  "eventId": "%s",
                  "eventType": "TenantProvisioningCompleted",
                  "eventVersion": 1,
                  "occurredAt": "2026-12-04T08:05:00Z",
                  "payload": {
                    "tenantId": "%s",
                    "provisioningRequestId": "%s",
                    "status": "READY"
                  }
                }
                """.formatted(eventId, tenantId, requestId);

        var completed = validator.parseAndValidate(completedJson.getBytes(StandardCharsets.UTF_8));
        assertThat(completed).isInstanceOf(ProvisioningResultEventValidator.CompletedResult.class);

        String failedJson = """
                {
                  "eventId": "%s",
                  "eventType": "TenantProvisioningFailed",
                  "eventVersion": 1,
                  "occurredAt": "2026-12-04T08:05:00Z",
                  "payload": {
                    "tenantId": "%s",
                    "provisioningRequestId": "%s",
                    "status": "FAILED",
                    "failureCode": "TENANT_SCHEMA_MIGRATION_FAILED",
                    "failureMessage": "Tenant schema migration failed."
                  }
                }
                """.formatted(UUID.randomUUID(), tenantId, requestId);

        var failed = validator.parseAndValidate(failedJson.getBytes(StandardCharsets.UTF_8));
        assertThat(failed).isInstanceOf(ProvisioningResultEventValidator.FailedResult.class);
    }

    @Test
    void rejectsUnsupportedVersionInvalidUuidAndBadEventType() {
        String wrongVersion = """
                {
                  "eventId": "%s",
                  "eventType": "TenantProvisioningCompleted",
                  "eventVersion": 3,
                  "occurredAt": "2026-12-04T08:05:00Z",
                  "payload": {
                    "tenantId": "%s",
                    "provisioningRequestId": "%s",
                    "status": "READY"
                  }
                }
                """.formatted(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());

        assertThatThrownBy(() -> validator.parseAndValidate(wrongVersion.getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(ProvisioningResultRejectedException.class)
                .extracting("errorCode")
                .isEqualTo("UNSUPPORTED_EVENT_VERSION");

        assertThatThrownBy(() -> validator.parseAndValidate("{broken".getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(ProvisioningResultRejectedException.class)
                .extracting("errorCode")
                .isEqualTo("INVALID_JSON");
    }
}
