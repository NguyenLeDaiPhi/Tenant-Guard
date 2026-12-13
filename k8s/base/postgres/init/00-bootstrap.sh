#!/bin/sh
set -eu

psql --set=ON_ERROR_STOP=1 \
  --set=auth_user="$AUTH_DB_USER" \
  --set=auth_password="$AUTH_DB_PASSWORD" \
  --set=tenant_password="$TENANT_DB_PASSWORD" \
  --set=tenant_migration_password="$TENANT_MIGRATION_PASSWORD" \
  --set=order_service_password="$ORDER_SERVICE_PASSWORD" \
  --set=order_service_migration_password="$ORDER_SERVICE_MIGRATION_PASSWORD" \
  --file=/docker-entrypoint-initdb.d/tenant-registry-bootstrap.sql
