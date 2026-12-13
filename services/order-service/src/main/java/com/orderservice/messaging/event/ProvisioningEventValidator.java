package com.orderservice.messaging.event;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.UUID;

import org.springframework.stereotype.Component;

import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Component
public class ProvisioningEventValidator {

    private final ObjectMapper objectMapper;

    public ProvisioningEventValidator(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public TenantProvisioningRequestedEvent parseAndValidateRequested(byte[] body) {
        if (body == null || body.length == 0) {
            throw new ProvisioningEventValidationException("EMPTY_MESSAGE", "Message payload is empty.");
        }

        JsonNode root;
        try {
            root = objectMapper.readTree(body);
        } catch (Exception ex) {
            throw new ProvisioningEventValidationException("INVALID_JSON", "Message body is not valid JSON.", ex);
        }

        if (root == null || !root.isObject()) {
            throw new ProvisioningEventValidationException("INVALID_ENVELOPE", "Event envelope must be a JSON object.");
        }

        UUID eventId = requireUuid(root, "eventId");
        String eventType = requireText(root, "eventType");
        if (!TenantProvisioningRequestedEvent.EVENT_TYPE.equals(eventType)) {
            throw new ProvisioningEventValidationException(
                    "UNSUPPORTED_EVENT_TYPE",
                    "Unsupported eventType: " + eventType);
        }

        int eventVersion = requireInt(root, "eventVersion");
        if (eventVersion != TenantProvisioningRequestedEvent.SUPPORTED_VERSION) {
            throw new ProvisioningEventValidationException(
                    "UNSUPPORTED_EVENT_VERSION",
                    "Unsupported eventVersion: " + eventVersion);
        }

        Instant occurredAt = requireInstant(root, "occurredAt");

        JsonNode payload = root.get("payload");
        if (payload == null || !payload.isObject()) {
            throw new ProvisioningEventValidationException("MISSING_PAYLOAD", "Event payload object is required.");
        }

        UUID tenantId = requireUuid(payload, "tenantId");
        UUID provisioningRequestId = requireUuid(payload, "provisioningRequestId");

        return new TenantProvisioningRequestedEvent(
                eventId,
                eventType,
                eventVersion,
                occurredAt,
                new TenantProvisioningRequestedEvent.Payload(tenantId, provisioningRequestId));
    }

    private static UUID requireUuid(JsonNode node, String fieldName) {
        String raw = requireText(node, fieldName);
        try {
            return UUID.fromString(raw);
        } catch (IllegalArgumentException ex) {
            throw new ProvisioningEventValidationException(
                    "INVALID_UUID",
                    "Field '" + fieldName + "' must be a valid UUID.",
                    ex);
        }
    }

    private static String requireText(JsonNode node, String fieldName) {
        JsonNode child = node.get(fieldName);
        if (child == null || child.isNull() || !child.isString() || child.asString().isBlank()) {
            throw new ProvisioningEventValidationException(
                    "MISSING_FIELD",
                    "Required field '" + fieldName + "' is missing or blank.");
        }
        return child.asString().trim();
    }

    private static int requireInt(JsonNode node, String fieldName) {
        JsonNode child = node.get(fieldName);
        if (child == null || child.isNull() || !child.canConvertToInt()) {
            throw new ProvisioningEventValidationException(
                    "INVALID_EVENT_VERSION",
                    "Required integer field '" + fieldName + "' is missing or invalid.");
        }
        return child.asInt();
    }

    private static Instant requireInstant(JsonNode node, String fieldName) {
        String raw = requireText(node, fieldName);
        try {
            return Instant.parse(raw);
        } catch (DateTimeParseException ex) {
            throw new ProvisioningEventValidationException(
                    "INVALID_TIMESTAMP",
                    "Field '" + fieldName + "' must be a valid ISO-8601 UTC timestamp.",
                    ex);
        }
    }
}
