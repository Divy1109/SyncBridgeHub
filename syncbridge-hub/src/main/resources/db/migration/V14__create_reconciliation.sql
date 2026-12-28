-- ENT-15, ENT-16 (docs/10): reconciliation runs and the differences they find (WF-11, T-5.6).
CREATE TABLE recon.reconciliation_run (
    id                  uuid PRIMARY KEY,
    trigger             text        NOT NULL CHECK (trigger IN ('SCHEDULED', 'OPERATOR', 'POST_BACKFILL')),
    scope               text[]      NOT NULL,
    since               timestamptz,
    status              text        NOT NULL DEFAULT 'RUNNING'
                                    CHECK (status IN ('RUNNING', 'COMPLETED', 'FAILED', 'CANCELLED')),
    records_compared    int         NOT NULL DEFAULT 0,
    diffs_found         int         NOT NULL DEFAULT 0,
    diffs_auto_repaired int         NOT NULL DEFAULT 0,
    skipped_in_flight   int         NOT NULL DEFAULT 0,
    api_calls_used      int         NOT NULL DEFAULT 0,
    requested_by        text        NOT NULL,
    reason              text,
    error_code          text,
    correlation_id      uuid        NOT NULL,
    started_at          timestamptz NOT NULL DEFAULT now(),
    completed_at        timestamptz,
    updated_at          timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT ck_recon_completed_at CHECK (status = 'RUNNING' OR completed_at IS NOT NULL)
);
-- At most one run at a time.
CREATE UNIQUE INDEX ux_recon_single_running ON recon.reconciliation_run ((true)) WHERE status = 'RUNNING';
CREATE INDEX ix_recon_run_started ON recon.reconciliation_run (status, started_at);

CREATE TABLE recon.reconciliation_diff (
    id              uuid PRIMARY KEY,
    run_id          uuid        NOT NULL REFERENCES recon.reconciliation_run (id) ON DELETE CASCADE,
    entity          text        NOT NULL,
    sf_id           text,
    erp_id          text,
    record_key      text        GENERATED ALWAYS AS (coalesce(erp_id, sf_id)) STORED,
    diff_type       text        NOT NULL CHECK (diff_type IN ('MISSING_IN_ERP', 'MISSING_IN_SALESFORCE',
                                    'FIELD_MISMATCH', 'STATUS_MISMATCH', 'MISSING_SAGA', 'STUCK_PENDING',
                                    'ORPHAN_RESERVATION')),
    field_group     text,
    details         jsonb       NOT NULL DEFAULT '{}',
    repair_action   text        NOT NULL CHECK (repair_action IN ('WRITE_TO_SALESFORCE', 'SEND_TO_ERP', 'START_SAGA',
                                    'RELEASE_RESERVATION', 'NONE')),
    auto_repairable boolean     NOT NULL DEFAULT false,
    status          text        NOT NULL DEFAULT 'OPEN' CHECK (status IN ('OPEN', 'REPAIR_QUEUED', 'REPAIR_APPLIED',
                                    'REPAIRED', 'REPAIR_FAILED', 'DISMISSED', 'AUTO_RESOLVED')),
    repair_ref      text,
    actioned_by     text,
    action_reason   text,
    actioned_at     timestamptz,
    verified_at     timestamptz,
    created_at      timestamptz NOT NULL DEFAULT now(),
    updated_at      timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT ck_diff_record CHECK (sf_id IS NOT NULL OR erp_id IS NOT NULL),
    CONSTRAINT ck_diff_verified CHECK (status <> 'REPAIRED' OR verified_at IS NOT NULL)
);
CREATE INDEX ix_recon_diff_run ON recon.reconciliation_diff (run_id);
CREATE INDEX ix_recon_diff_status ON recon.reconciliation_diff (status)
    WHERE status IN ('OPEN', 'REPAIR_QUEUED', 'REPAIR_APPLIED', 'REPAIR_FAILED');
CREATE INDEX ix_recon_diff_record ON recon.reconciliation_diff (entity, sf_id);
-- A drift is reported once while it is open or being repaired; a later run that sees it again counts it.
CREATE UNIQUE INDEX ux_recon_diff_open ON recon.reconciliation_diff
    (entity, record_key, diff_type, coalesce(field_group, ''))
    WHERE status IN ('OPEN', 'REPAIR_QUEUED', 'REPAIR_APPLIED');

GRANT SELECT, INSERT, UPDATE ON recon.reconciliation_run, recon.reconciliation_diff TO syncbridge_app;
GRANT SELECT, DELETE ON recon.reconciliation_run, recon.reconciliation_diff TO syncbridge_retention;
GRANT SELECT ON recon.reconciliation_run, recon.reconciliation_diff TO syncbridge_readonly;
