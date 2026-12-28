-- V13 · ENT-04 ingest.backfill_run (docs/10 §4, WF-09, FR-04, UC-10). Phase: expand.

CREATE TABLE ingest.backfill_run (
    id               uuid        PRIMARY KEY,
    trigger          text        NOT NULL CHECK (trigger IN ('GAP_EVENT', 'INVALID_REPLAY_ID', 'OPERATOR',
                                                             'RECONCILIATION')),
    entity           text        NOT NULL CHECK (entity IN ('account', 'opportunity')),
    window_start     timestamptz NOT NULL,
    window_end       timestamptz NOT NULL,
    method           text        CHECK (method IN ('REST_QUERY', 'BULK_API_2')),
    bulk_job_id      text,
    next_cursor      text,
    status           text        NOT NULL DEFAULT 'PENDING'
                                 CHECK (status IN ('PENDING', 'RUNNING', 'COMPLETED', 'FAILED', 'CANCELLED')),
    records_found    int         NOT NULL DEFAULT 0 CHECK (records_found >= 0),
    records_enqueued int         NOT NULL DEFAULT 0 CHECK (records_enqueued >= 0),
    api_calls_used   int         NOT NULL DEFAULT 0 CHECK (api_calls_used >= 0),
    requested_by     text        NOT NULL,
    reason           text        CHECK (reason IS NULL OR char_length(reason) BETWEEN 10 AND 500),
    error_code       text,
    claimed_by       text,
    lease_until      timestamptz,
    correlation_id   uuid        NOT NULL,
    started_at       timestamptz,
    completed_at     timestamptz,
    created_at       timestamptz NOT NULL DEFAULT now(),
    updated_at       timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT ck_backfill_window CHECK (window_start < window_end),
    CONSTRAINT ck_backfill_operator_reason CHECK (trigger <> 'OPERATOR' OR reason IS NOT NULL),
    CONSTRAINT ck_backfill_method CHECK (status <> 'COMPLETED' OR method IS NOT NULL)
);
-- INV-07: one active run per entity.
CREATE UNIQUE INDEX ux_backfill_active ON ingest.backfill_run (entity) WHERE status IN ('PENDING', 'RUNNING');
CREATE INDEX ix_backfill_status ON ingest.backfill_run (status, created_at);

GRANT SELECT, INSERT, UPDATE ON ingest.backfill_run TO syncbridge_app;
GRANT SELECT, DELETE ON ingest.backfill_run TO syncbridge_retention;
GRANT SELECT ON ingest.backfill_run TO syncbridge_readonly;
