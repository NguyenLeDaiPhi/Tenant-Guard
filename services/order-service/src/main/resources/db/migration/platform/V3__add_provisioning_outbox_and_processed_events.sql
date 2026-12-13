-- Forward-only platform migration: add processed_events, outbox_events, and lifecycle timestamps
-- Executed by order_service_migrator role

ALTER TABLE order_service.tenant_schema_registry
    ADD COLUMN IF NOT EXISTS started_at TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS completed_at TIMESTAMPTZ,
    ADD COLUMN IF NOT EXISTS last_event_id UUID;

CREATE TABLE order_service.processed_events (
    event_id                 UUID          PRIMARY KEY,
    event_type               VARCHAR(150)  NOT NULL,
    tenant_id                UUID,
    provisioning_request_id  VARCHAR(255),
    outcome                  VARCHAR(30)   NOT NULL,
    processed_at             TIMESTAMPTZ   NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX processed_events_tenant_idx
    ON order_service.processed_events (tenant_id, processed_at DESC);

CREATE TABLE order_service.outbox_events (
    id              UUID          PRIMARY KEY,
    aggregate_type  VARCHAR(64)   NOT NULL,
    aggregate_id    UUID          NOT NULL,
    event_type      VARCHAR(100)  NOT NULL,
    event_version   INTEGER       NOT NULL,
    payload         JSONB         NOT NULL,
    status          VARCHAR(24)   NOT NULL,
    attempt_count   INTEGER       NOT NULL DEFAULT 0,
    created_at      TIMESTAMPTZ   NOT NULL,
    published_at    TIMESTAMPTZ,
    next_retry_at   TIMESTAMPTZ   NOT NULL,
    lock_owner      VARCHAR(128),
    lock_expires_at TIMESTAMPTZ,
    lock_version    BIGINT        NOT NULL DEFAULT 0,
    last_error      VARCHAR(1000),
    CONSTRAINT order_outbox_events_version_check CHECK (event_version > 0),
    CONSTRAINT order_outbox_events_attempt_check CHECK (attempt_count >= 0),
    CONSTRAINT order_outbox_events_status_check
        CHECK (status IN ('PENDING', 'PROCESSING', 'PUBLISHED', 'FAILED')),
    CONSTRAINT order_outbox_events_processing_lease_check
        CHECK (status <> 'PROCESSING' OR (lock_owner IS NOT NULL AND lock_expires_at IS NOT NULL)),
    CONSTRAINT order_outbox_events_published_at_check
        CHECK (status <> 'PUBLISHED' OR published_at IS NOT NULL)
);

CREATE INDEX order_outbox_events_eligible_idx
    ON order_service.outbox_events (next_retry_at, created_at)
    WHERE status = 'PENDING';

CREATE INDEX order_outbox_events_expired_lease_idx
    ON order_service.outbox_events (lock_expires_at, created_at)
    WHERE status = 'PROCESSING';

CREATE INDEX order_outbox_events_aggregate_idx
    ON order_service.outbox_events (aggregate_type, aggregate_id);

GRANT SELECT, INSERT, UPDATE, DELETE
    ON order_service.processed_events, order_service.outbox_events
    TO order_service;

COMMENT ON TABLE order_service.processed_events IS
    'Idempotency ledger for consumed RabbitMQ events in Order Service';

COMMENT ON TABLE order_service.outbox_events IS
    'Transactional outbox for Order Service domain and provisioning result events';
