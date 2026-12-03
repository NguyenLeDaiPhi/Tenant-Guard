CREATE TABLE tenant_service.tenant_provisioning (
    id UUID PRIMARY KEY,
    tenant_id UUID NOT NULL UNIQUE REFERENCES tenant_service.tenants(id) ON DELETE CASCADE,
    status VARCHAR(24) NOT NULL,
    last_error VARCHAR(1000),
    created_at TIMESTAMPTZ NOT NULL,
    updated_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT tenant_provisioning_status_check
        CHECK (status IN ('PENDING', 'IN_PROGRESS', 'READY', 'FAILED'))
);

CREATE INDEX tenant_provisioning_status_idx
    ON tenant_service.tenant_provisioning (status, updated_at);

CREATE TABLE tenant_service.outbox_events (
    id UUID PRIMARY KEY,
    aggregate_type VARCHAR(64) NOT NULL,
    aggregate_id UUID NOT NULL,
    event_type VARCHAR(100) NOT NULL,
    event_version INTEGER NOT NULL,
    payload JSONB NOT NULL,
    status VARCHAR(24) NOT NULL,
    attempt_count INTEGER NOT NULL DEFAULT 0,
    created_at TIMESTAMPTZ NOT NULL,
    published_at TIMESTAMPTZ,
    next_retry_at TIMESTAMPTZ NOT NULL,
    lock_owner VARCHAR(128),
    lock_expires_at TIMESTAMPTZ,
    last_error VARCHAR(1000),
    CONSTRAINT outbox_events_version_check CHECK (event_version > 0),
    CONSTRAINT outbox_events_attempt_check CHECK (attempt_count >= 0),
    CONSTRAINT outbox_events_status_check
        CHECK (status IN ('PENDING', 'PROCESSING', 'PUBLISHED', 'FAILED')),
    CONSTRAINT outbox_events_processing_lease_check
        CHECK (status <> 'PROCESSING' OR (lock_owner IS NOT NULL AND lock_expires_at IS NOT NULL)),
    CONSTRAINT outbox_events_published_at_check
        CHECK (status <> 'PUBLISHED' OR published_at IS NOT NULL)
);

CREATE INDEX outbox_events_eligible_idx
    ON tenant_service.outbox_events (next_retry_at, created_at)
    WHERE status = 'PENDING';

CREATE INDEX outbox_events_expired_lease_idx
    ON tenant_service.outbox_events (lock_expires_at, created_at)
    WHERE status = 'PROCESSING';

CREATE INDEX outbox_events_aggregate_idx
    ON tenant_service.outbox_events (aggregate_type, aggregate_id);
