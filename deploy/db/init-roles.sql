-- Database roles and databases for SyncBridge (docs/10 §2, ADR-0005).
-- Run once by the PostgreSQL administrator (RDS master user via SSM session, runbook step 9 of docs/19 §5;
-- the local Compose stack and Testcontainers run it as an init script).
-- Passwords come from psql variables, never from this file:
--   psql -v migrator_pw=... -v app_pw=... -v retention_pw=... -v erp_pw=... -f init-roles.sql
\set ON_ERROR_STOP on

CREATE ROLE syncbridge_migrator LOGIN PASSWORD :'migrator_pw';
CREATE ROLE syncbridge_app LOGIN PASSWORD :'app_pw';
CREATE ROLE syncbridge_retention LOGIN PASSWORD :'retention_pw';
CREATE ROLE syncbridge_readonly NOLOGIN;
CREATE ROLE erp_app LOGIN PASSWORD :'erp_pw';

-- Session limits (docs/13 §2.1).
ALTER ROLE syncbridge_app SET lock_timeout = '2s';
ALTER ROLE syncbridge_app SET statement_timeout = '5s';
ALTER ROLE syncbridge_app SET idle_in_transaction_session_timeout = '30s';
ALTER ROLE syncbridge_retention SET lock_timeout = '2s';
ALTER ROLE syncbridge_retention SET statement_timeout = '30s';

-- On RDS the master user is not a superuser: since PostgreSQL 16 it may give a database to a role only when it can
-- SET ROLE to it, so it joins the two owner roles first (found by the first AWS run, 16 Dec 2026).
GRANT syncbridge_migrator, erp_app TO CURRENT_USER;

-- The migrator owns the hub database, so it owns `public` (PostgreSQL 15+ pg_database_owner) and the Flyway history.
CREATE DATABASE syncbridge OWNER syncbridge_migrator;
REVOKE ALL ON DATABASE syncbridge FROM PUBLIC;
GRANT CONNECT ON DATABASE syncbridge TO syncbridge_app, syncbridge_retention, syncbridge_readonly;

-- The mock ERP has its own database and login; it has no access to `syncbridge`.
CREATE DATABASE erp OWNER erp_app;
REVOKE ALL ON DATABASE erp FROM PUBLIC;
