package com.orderservice.messaging.event;

import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ProvisioningEventValidatorTest {

    private final ObjectMapper objectMapper = JsonMapper.builder().build();
    private final ProvisioningEventValidator validator = new ProvisioningEventValidator(objectMapper);

    @Test
    void parsesValidV1RequestedEvent() {
        UUID eventId = UUID.randomUUID();
        UUID tenantId = UUID.randomUUID();
        UUID requestId = UUID.randomUUID();
        String json = """
                {
                  "eventId": "%s",
                  "eventType": "TenantProvisioningRequested",
                  "eventVersion": 1,
                  "occurredAt": "2026-12-04T08:00:00Z",
                  "payload": {
                    "tenantId": "%s",
                    "provisioningRequestId": "%s"
                  }
                }
                """.formatted(eventId, tenantId, requestId);

        TenantProvisioningRequestedEvent event =
                validator.parseAndValidateRequested(json.getBytes(StandardCharsets.UTF_8));

        assertThat(event.eventId()).isEqualTo(eventId);
        assertThat(event.eventType()).isEqualTo("TenantProvisioningRequested");
        assertThat(event.eventVersion()).isEqualTo(1);
        assertThat(event.occurredAt()).isEqualTo(Instant.parse("2026-12-04T08:00:00Z"));
        assertThat(event.payload().tenantId()).isEqualTo(tenantId);
        assertThat(event.payload().provisioningRequestId()).isEqualTo(requestId);
    }

    @Test
    void ignoresUntrustedSchemaNameEvenIfPresentInPayload() {
        UUID eventId = UUID.randomUUID();
        UUID tenantId = UUID.randomUUID();
        UUID requestId = UUID.randomUUID();
        String json = """
                {
                  "eventId": "%s",
                  "eventType": "TenantProvisioningRequested",
                  "eventVersion": 1,
                  "occurredAt": "2026-12-04T08:00:00Z",
                  "payload": {
                    "tenantId": "%s",
                    "provisioningRequestId": "%s",
                    "schemaName": "public; DROP TABLE users;"
                  }
                }
                """.formatted(eventId, tenantId, requestId);

        TenantProvisioningRequestedEvent event =
                validator.parseAndValidateRequested(json.getBytes(StandardCharsets.UTF_8));
        assertThat(event.payload().tenantId()).isEqualTo(tenantId);
        assertThat(event.payload().provisioningRequestId()).isEqualTo(requestId);
    }

    @Test
    void rejectsUnsupportedEventVersion() {
        String json = """
                {
                  "eventId": "%s",
                  "eventType": "TenantProvisioningRequested",
                  "eventVersion": 2,
                  "occurredAt": "2026-12-04T08:00:00Z",
                  "payload": {
                    "tenantId": "%s",
                    "provisioningRequestId": "%s"
                  }
                }
                """.formatted(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());

        assertThatThrownBy(() -> validator.parseAndValidateRequested(json.getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(ProvisioningEventValidationException.class)
                .extracting("errorCode")
                .isEqualTo("UNSUPPORTED_EVENT_VERSION");
    }

    @Test
    void rejectsInvalidTenantUuid() {
        String json = """
                {
                  "eventId": "%s",
                  "eventType": "TenantProvisioningRequested",
                  "eventVersion": 1,
                  "occurredAt": "2026-12-04T08:00:00Z",
                  "payload": {
                    "tenantId": "not-a-uuid",
                    "provisioningRequestId": "%s"
                  }
                }
                """.formatted(UUID.randomUUID(), UUID.randomUUID());

        assertThatThrownBy(() -> validator.parseAndValidateRequested(json.getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(ProvisioningEventValidationException.class)
                .extracting("errorCode")
                .isEqualTo("INVALID_UUID");
    }

    @Test
    void rejectsMalformedJsonAndUnsupportedEventType() {
        assertThatThrownBy(() -> validator.parseAndValidateRequested("{bad-json".getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(ProvisioningEventValidationException.class)
                .extracting("errorCode")
                .isEqualTo("INVALID_JSON");

        String wrongType = """
                {
                  "eventId": "%s",
                  "eventType": "SomethingElse",
                  "eventVersion": 1,
                  "occurredAt": "2026-12-04T08:00:00Z",
                  "payload": {
                    "tenantId": "%s",
                    "provisioningRequestId": "%s"
                  }
                }
                """.formatted(UUID.randomUUID(), UUID.randomUUID(), UUID.randomUUID());

        assertThatThrownBy(() -> validator.parseAndValidateRequested(wrongType.getBytes(StandardCharsets.UTF_8)))
                .isInstanceOf(ProvisioningEventValidationException.class)
                .extracting("errorCode")
                .isEqualTo("UNSUPPORTED_EVENT_TYPE");
    }
}
