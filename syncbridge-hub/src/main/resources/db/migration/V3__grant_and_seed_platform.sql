-- V3 · Grants and seed rows for the platform control tables (docs/10 §2 roles, §8 retention). Phase: expand.

GRANT SELECT, INSERT, UPDATE ON platform.leader_lease TO syncbridge_app;
GRANT SELECT, UPDATE ON platform.flow_control TO syncbridge_app;
-- INV-11: audit rows are never changed by the application.
GRANT SELECT, INSERT ON platform.audit_event TO syncbridge_app;
GRANT SELECT, INSERT, UPDATE, DELETE ON platform.ops_command TO syncbridge_app;

GRANT SELECT, DELETE ON platform.audit_event TO syncbridge_retention;
GRANT SELECT ON platform.leader_lease, platform.flow_control, platform.audit_event TO syncbridge_readonly;

INSERT INTO platform.flow_control (flow_id) VALUES
    ('inbox-processing'), ('order-saga'), ('erp-dispatch'), ('erp-event-intake'), ('sf-write'),
    ('reconciliation-repair'), ('backfill');
