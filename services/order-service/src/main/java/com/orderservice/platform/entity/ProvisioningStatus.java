package com.orderservice.platform.entity;

/**
 * Lifecycle states for a tenant schema provisioning request in the Order Service.
 *
 * <p>State machine:
 * <pre>
 *   PENDING → PROVISIONING → READY
 *                         ↘ FAILED
 * </pre>
 *
 * <ul>
 *   <li>{@code PENDING}      — provisioning request received; schema creation not yet started.</li>
 *   <li>{@code PROVISIONING} — schema creation and migration are in progress.</li>
 *   <li>{@code READY}        — all tenant-schema migrations applied; tenant may access Order data.</li>
 *   <li>{@code FAILED}       — schema provisioning failed; see {@code errorCode} / {@code errorMessage}.</li>
 * </ul>
 *
 * <p>These values must match the {@code tenant_schema_registry_status_check} constraint defined in
 * {@code V1__create_order_service_platform_schema.sql}.
 */
public enum ProvisioningStatus {
    PENDING,
    PROVISIONING,
    READY,
    FAILED
}
