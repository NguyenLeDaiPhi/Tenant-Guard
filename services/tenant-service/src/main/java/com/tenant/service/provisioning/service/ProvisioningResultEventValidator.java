package com.tenant.service.provisioning.service;

import com.tenant.service.provisioning.event.TenantProvisioningCompletedEvent;
import com.tenant.service.provisioning.event.TenantProvisioningFailedEvent;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.UUID;

@Component
public class ProvisioningResultEventValidator {

    private final ObjectMapper objectMapper;

    public ProvisioningResultEventValidator(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    public sealed interface ValidatedResult permits CompletedResult, FailedResult {}

    public record CompletedResult(TenantProvisioningCompletedEvent event) implements ValidatedResult {}

    public record FailedResult(TenantProvisioningFailedEvent event) implements ValidatedResult {}

    public ValidatedResult parseAndValidate(byte[] body) {
        if (body == null || body.length == 0) {
            throw new ProvisioningResultRejectedException("EMPTY_MESSAGE", "Result message body is empty.");
        }

        JsonNode root;
        try {
            root = objectMapper.readTree(body);
        } catch (Exception ex) {
            throw new ProvisioningResultRejectedException("INVALID_JSON", "Result message body is not valid JSON.", ex);
        }

        if (root == null || !root.isObject()) {
            throw new ProvisioningResultRejectedException("INVALID_ENVELOPE", "Result event envelope must be a JSON object.");
        }

        UUID eventId = requireUuid(root, "eventId");
        String eventType = requireText(root, "eventType");
        int eventVersion = requireInt(root, "eventVersion");
        if (eventVersion != 1) {
            throw new ProvisioningResultRejectedException(
                    "UNSUPPORTED_EVENT_VERSION",
                    "Unsupported result eventVersion: " + eventVersion);
        }
        Instant occurredAt = requireInstant(root, "occurredAt");

        JsonNode payload = root.get("payload");
        if (payload == null || !payload.isObject()) {
            throw new ProvisioningResultRejectedException("MISSING_PAYLOAD", "Result event payload object is required.");
        }

        UUID tenantId = requireUuid(payload, "tenantId");
        UUID provisioningRequestId = requireUuid(payload, "provisioningRequestId");

        if (TenantProvisioningCompletedEvent.EVENT_TYPE.equals(eventType)) {
            String status = requireText(payload, "status");
            if (!TenantProvisioningCompletedEvent.STATUS_READY.equals(status)) {
                throw new ProvisioningResultRejectedException(
                        "INVALID_COMPLETION_STATUS",
                        "Expected READY status for TenantProvisioningCompleted but got: " + status);
            }
            return new CompletedResult(new TenantProvisioningCompletedEvent(
                    eventId, eventType, eventVersion, occurredAt,
                    new TenantProvisioningCompletedEvent.Payload(tenantId, provisioningRequestId, status)));
        }

        if (TenantProvisioningFailedEvent.EVENT_TYPE.equals(eventType)) {
            String status = optionalText(payload, "status", "FAILED");
            String failureCode = requireText(payload, "failureCode");
            String failureMessage = optionalText(payload, "failureMessage", "Tenant schema provisioning failed.");
            return new FailedResult(new TenantProvisioningFailedEvent(
                    eventId, eventType, eventVersion, occurredAt,
                    new TenantProvisioningFailedEvent.Payload(
                            tenantId, provisioningRequestId, status, failureCode, failureMessage)));
        }

        throw new ProvisioningResultRejectedException(
                "UNSUPPORTED_EVENT_TYPE",
                "Unsupported provisioning result eventType: " + eventType);
    }

    private static UUID requireUuid(JsonNode node, String fieldName) {
        String raw = requireText(node, fieldName);
        try {
            return UUID.fromString(raw);
        } catch (IllegalArgumentException ex) {
            throw new ProvisioningResultRejectedException(
                    "INVALID_UUID",
                    "Field '" + fieldName + "' must be a valid UUID.",
                    ex);
        }
    }

    private static String requireText(JsonNode node, String fieldName) {
        JsonNode child = node.get(fieldName);
        if (child == null || child.isNull() || !child.isString() || child.asString().isBlank()) {
            throw new ProvisioningResultRejectedException(
                    "MISSING_FIELD",
                    "Required field '" + fieldName + "' is missing or blank.");
        }
        return child.asString().trim();
    }

    private static String optionalText(JsonNode node, String fieldName, String fallback) {
        JsonNode child = node.get(fieldName);
        if (child == null || child.isNull() || !child.isString() || child.asString().isBlank()) {
            return fallback;
        }
        return child.asString().trim();
    }

    private static int requireInt(JsonNode node, String fieldName) {
        JsonNode child = node.get(fieldName);
        if (child == null || child.isNull() || !child.canConvertToInt()) {
            throw new ProvisioningResultRejectedException(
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
            throw new ProvisioningResultRejectedException(
                    "INVALID_TIMESTAMP",
                    "Field '" + fieldName + "' must be a valid ISO-8601 UTC timestamp.",
                    ex);
        }
    }
}
