-- Platform schema for Order Service control plane
-- Executed by order_service_migrator role
-- This creates the platform schema and tenant registry

CREATE SCHEMA IF NOT EXISTS order_service;

CREATE TABLE order_service.tenant_schema_registry (
    tenant_id          UUID          PRIMARY KEY,
    schema_name        VARCHAR(100)  NOT NULL UNIQUE,
    provisioning_status VARCHAR(30)  NOT NULL,
    schema_version     VARCHAR(50),
    provisioning_request_id VARCHAR(255),
    error_code         VARCHAR(100),
    error_message      VARCHAR(1000),
    created_at         TIMESTAMPTZ   NOT NULL,
    updated_at         TIMESTAMPTZ   NOT NULL,
    CONSTRAINT tenant_schema_registry_status_check
        CHECK (provisioning_status IN ('PENDING', 'PROVISIONING', 'READY', 'FAILED')),
    CONSTRAINT tenant_schema_registry_schema_name_check
        CHECK (schema_name ~ '^tenant_[a-f0-9]{32}$')
);

COMMENT ON TABLE order_service.tenant_schema_registry IS
    'Tracks per-tenant schema provisioning state in the Order Service';
