-- Intentionally invalid SQL to verify real Flyway tenant migration failure handling
CREATE TABLE broken_orders (
    id UUID PRIMARY KEY,
    invalid_column NON_EXISTENT_SQL_TYPE NOT NULL
);
