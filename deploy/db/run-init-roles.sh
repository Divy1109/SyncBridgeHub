#!/bin/sh
# Wrapper for the PostgreSQL image's /docker-entrypoint-initdb.d: runs init-roles.sql with passwords from the
# environment. Local and test use only; in AWS the runbook runs init-roles.sql with values from SSM.
set -e
psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname "$POSTGRES_DB" \
  -v migrator_pw="${SB_MIGRATOR_PASSWORD:?}" -v app_pw="${SB_APP_PASSWORD:?}" \
  -v retention_pw="${SB_RETENTION_PASSWORD:?}" -v erp_pw="${SB_ERP_PASSWORD:?}" \
  -f /sb-init/init-roles.sql
