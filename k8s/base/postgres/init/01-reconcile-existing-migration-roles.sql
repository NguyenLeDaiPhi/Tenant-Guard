SELECT format(
    'CREATE ROLE %I LOGIN PASSWORD %L NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION',
    :'auth_user',
    :'auth_password'
)
WHERE NOT EXISTS (
    SELECT 1 FROM pg_roles WHERE rolname = :'auth_user'
)
\gexec

SELECT format(
    'CREATE ROLE %I LOGIN PASSWORD %L NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION',
    'tenant_service',
    :'tenant_password'
)
WHERE NOT EXISTS (
    SELECT 1 FROM pg_roles WHERE rolname = 'tenant_service'
)
\gexec

SELECT format(
    'CREATE ROLE %I LOGIN PASSWORD %L NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION',
    'tenant_service_migrator',
    :'tenant_migration_password'
)
WHERE NOT EXISTS (
    SELECT 1 FROM pg_roles WHERE rolname = 'tenant_service_migrator'
)
\gexec

SELECT format(
    'CREATE ROLE %I LOGIN PASSWORD %L NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION',
    'order_service',
    :'order_service_password'
)
WHERE NOT EXISTS (
    SELECT 1 FROM pg_roles WHERE rolname = 'order_service'
)
\gexec

SELECT format(
    'CREATE ROLE %I LOGIN PASSWORD %L NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION',
    'order_service_migrator',
    :'order_service_migration_password'
)
WHERE NOT EXISTS (
    SELECT 1 FROM pg_roles WHERE rolname = 'order_service_migrator'
)
\gexec

GRANT CONNECT ON DATABASE tenantguard TO :"auth_user";
GRANT USAGE, CREATE ON SCHEMA public TO :"auth_user";

CREATE SCHEMA IF NOT EXISTS auth_service AUTHORIZATION :"auth_user";
ALTER SCHEMA auth_service OWNER TO :"auth_user";
GRANT USAGE, CREATE ON SCHEMA auth_service TO :"auth_user";

GRANT CONNECT ON DATABASE tenantguard TO tenant_service_migrator;
GRANT CONNECT ON DATABASE tenantguard TO tenant_service;

DO $transfer$
DECLARE
    tenant_transfer_complete BOOLEAN := FALSE;
BEGIN
    IF to_regclass('tenant_service.tenant_service_flyway_schema_history') IS NOT NULL THEN
        EXECUTE $query$
            SELECT EXISTS (
                SELECT 1
                FROM tenant_service.tenant_service_flyway_schema_history
                WHERE version = '3'
                  AND success
            )
        $query$ INTO tenant_transfer_complete;
    END IF;

    IF tenant_transfer_complete THEN
        REVOKE USAGE, CREATE ON SCHEMA public FROM tenant_service_migrator;
        REVOKE USAGE ON SCHEMA auth_service FROM tenant_service_migrator;
    ELSE
        GRANT USAGE, CREATE ON SCHEMA public TO tenant_service_migrator;
    END IF;
END
$transfer$;

CREATE SCHEMA IF NOT EXISTS tenant_service AUTHORIZATION tenant_service_migrator;
ALTER SCHEMA tenant_service OWNER TO tenant_service_migrator;
GRANT USAGE ON SCHEMA tenant_service TO tenant_service;
GRANT CREATE ON SCHEMA tenant_service TO tenant_service_migrator;

ALTER DEFAULT PRIVILEGES FOR ROLE tenant_service_migrator IN SCHEMA tenant_service
    GRANT SELECT, INSERT, UPDATE, DELETE ON TABLES TO tenant_service;
ALTER DEFAULT PRIVILEGES FOR ROLE tenant_service_migrator IN SCHEMA tenant_service
    GRANT USAGE, SELECT, UPDATE ON SEQUENCES TO tenant_service;

GRANT SELECT, INSERT, UPDATE, DELETE ON ALL TABLES IN SCHEMA tenant_service TO tenant_service;
GRANT USAGE, SELECT, UPDATE ON ALL SEQUENCES IN SCHEMA tenant_service TO tenant_service;

GRANT CONNECT ON DATABASE tenantguard TO order_service_migrator;
GRANT CONNECT ON DATABASE tenantguard TO order_service;
GRANT CREATE ON DATABASE tenantguard TO order_service_migrator;
