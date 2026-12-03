GRANT USAGE ON SCHEMA order_service TO order_service;
GRANT SELECT, INSERT, UPDATE, DELETE
    ON ALL TABLES IN SCHEMA order_service
    TO order_service;
GRANT USAGE, SELECT, UPDATE
    ON ALL SEQUENCES IN SCHEMA order_service
    TO order_service;

ALTER DEFAULT PRIVILEGES FOR ROLE order_service_migrator IN SCHEMA order_service
    GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO order_service;
ALTER DEFAULT PRIVILEGES FOR ROLE order_service_migrator IN SCHEMA order_service
    GRANT USAGE, SELECT, UPDATE ON SEQUENCES TO order_service;
