-- Tenant-specific migration: creates the orders table in the tenant schema
-- Executed by order_service_migrator with SET search_path to the tenant schema

CREATE TABLE orders (
    id          UUID         PRIMARY KEY,
    reference   VARCHAR(50)  NOT NULL UNIQUE,
    status      VARCHAR(30)  NOT NULL,
    created_at  TIMESTAMPTZ  NOT NULL,
    updated_at  TIMESTAMPTZ  NOT NULL,
    CONSTRAINT orders_status_check
        CHECK (status IN ('DRAFT', 'PENDING', 'CONFIRMED', 'CANCELLED'))
);

COMMENT ON TABLE orders IS 'Order foundation table - business columns added in future phases';
