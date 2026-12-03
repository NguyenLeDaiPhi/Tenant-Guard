-- Tenant-specific migration: creates the order_items table

CREATE TABLE order_items (
    id         UUID        PRIMARY KEY,
    order_id   UUID        NOT NULL REFERENCES orders(id) ON DELETE CASCADE,
    sku        VARCHAR(100) NOT NULL,
    quantity   INTEGER     NOT NULL CHECK (quantity > 0),
    created_at TIMESTAMPTZ NOT NULL,
    CONSTRAINT order_items_order_sku_uq UNIQUE (order_id, sku)
);

COMMENT ON TABLE order_items IS 'Order items foundation - business columns added in future phases';
