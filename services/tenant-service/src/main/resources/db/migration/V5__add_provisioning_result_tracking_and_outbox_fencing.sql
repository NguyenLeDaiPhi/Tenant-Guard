ALTER TABLE tenant_service.outbox_events
    ADD COLUMN IF NOT EXISTS lock_version BIGINT NOT NULL DEFAULT 0;

ALTER TABLE tenant_service.tenant_provisioning
    ADD COLUMN IF NOT EXISTS failure_code VARCHAR(100),
    ADD COLUMN IF NOT EXISTS started_at TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS completed_at TIMESTAMPTZ;

CREATE TABLE tenant_service.processed_events (
    event_id                 UUID          PRIMARY KEY,
    event_type               VARCHAR(150)  NOT NULL,
    tenant_id                UUID,
    provisioning_request_id  UUID,
    processed_at             TIMESTAMPTZ   NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX tenant_processed_events_tenant_idx
    ON tenant_service.processed_events (tenant_id, processed_at DESC);

GRANT SELECT, INSERT, UPDATE, DELETE
    ON tenant_service.processed_events
    TO tenant_service;
