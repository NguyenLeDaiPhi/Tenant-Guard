package com.tenant.service.outbox;

import com.tenant.service.provisioning.event.TenantProvisioningRequestedEvent;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class TenantProvisioningRequestedEventTest {

    private final ObjectMapper objectMapper = JsonMapper.builder().build();

    @Test
    void serializesAndDeserializesDocumentedEventContract() {
        UUID eventId = UUID.randomUUID();
        UUID tenantId = UUID.randomUUID();
        UUID provisioningRequestId = UUID.randomUUID();
        Instant occurredAt = Instant.parse("2026-11-27T08:30:00Z");

        TenantProvisioningRequestedEvent event = TenantProvisioningRequestedEvent.of(
                eventId, tenantId, provisioningRequestId, occurredAt);

        String json = objectMapper.writeValueAsString(event);
        JsonNode root = objectMapper.readTree(json);

        assertThat(root.get("eventId").asString()).isEqualTo(eventId.toString());
        assertThat(root.get("eventType").asString()).isEqualTo("TenantProvisioningRequested");
        assertThat(root.get("eventVersion").asInt()).isEqualTo(1);
        assertThat(root.get("occurredAt").asString()).isEqualTo("2026-11-27T08:30:00Z");
        assertThat(root.get("payload").get("tenantId").asString()).isEqualTo(tenantId.toString());
        assertThat(root.get("payload").get("provisioningRequestId").asString())
                .isEqualTo(provisioningRequestId.toString());
        assertThat(root.get("payload").size()).isEqualTo(2);

        TenantProvisioningRequestedEvent roundTripped =
                objectMapper.readValue(json, TenantProvisioningRequestedEvent.class);
        assertThat(roundTripped).isEqualTo(event);
    }
}
