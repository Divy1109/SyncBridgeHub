-- V1 · One schema per owning module (ADR-0005, docs/10 §2). Phase: expand.
-- Runs as syncbridge_migrator, which owns every object. Runtime roles get USAGE only; table grants are per table.
CREATE SCHEMA platform;
CREATE SCHEMA messaging;
CREATE SCHEMA ingest;
CREATE SCHEMA sync;
CREATE SCHEMA saga;
CREATE SCHEMA sfwriter;
CREATE SCHEMA salesforce;
CREATE SCHEMA recon;

GRANT USAGE ON SCHEMA platform, messaging, ingest, sync, saga, sfwriter, salesforce, recon
    TO syncbridge_app, syncbridge_retention, syncbridge_readonly;
