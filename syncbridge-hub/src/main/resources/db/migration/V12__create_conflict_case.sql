-- V12 · ENT-07 sync.conflict_case (docs/10 §4, ADR-0012, WF-10, FR-12, FR-13). Phase: expand.

CREATE TABLE sync.conflict_case (
    id                     uuid        PRIMARY KEY,
    case_type              text        NOT NULL CHECK (case_type IN ('FIELD_CONFLICT', 'ORDER_STATE_CONFLICT',
                                                                     'ORDER_AMENDMENT_UNSUPPORTED')),
    sync_record_id         uuid        NOT NULL REFERENCES sync.sync_record (id),
    entity                 text        NOT NULL,
    field_group            text,
    base_values            jsonb,
    sf_values              jsonb,
    erp_values             jsonb,
    sf_source_ts           timestamptz,
    erp_source_ts          timestamptz,
    strategy_applied       text        NOT NULL,
    status                 text        NOT NULL DEFAULT 'OPEN'
                                       CHECK (status IN ('OPEN', 'RESOLVED', 'DISMISSED', 'SUPERSEDED')),
    resolution             text        CHECK (resolution IN ('TAKE_SALESFORCE', 'TAKE_ERP', 'CUSTOM', 'NO_ACTION')),
    resolved_values        jsonb,
    resolution_reason      text        CHECK (resolution_reason IS NULL
                                              OR char_length(resolution_reason) BETWEEN 10 AND 500),
    resolved_by            text,
    resolved_at            timestamptz,
    trigger_inbox_event_id bigint,
    correlation_id         uuid        NOT NULL,
    version                bigint      NOT NULL DEFAULT 0,
    created_at             timestamptz NOT NULL DEFAULT now(),
    updated_at             timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT ck_conflict_field_group CHECK (case_type <> 'FIELD_CONFLICT' OR field_group IS NOT NULL),
    CONSTRAINT ck_conflict_custom_values CHECK (resolution IS DISTINCT FROM 'CUSTOM' OR resolved_values IS NOT NULL),
    CONSTRAINT ck_conflict_resolved CHECK (status <> 'RESOLVED' OR resolution IS NOT NULL),
    CONSTRAINT ck_conflict_closed_at CHECK (status = 'OPEN' OR resolved_at IS NOT NULL)
);
-- One open case per record, type and group: a newer conflicting change updates it instead (docs/10 ENT-07).
CREATE UNIQUE INDEX ux_conflict_open ON sync.conflict_case (sync_record_id, case_type, coalesce(field_group, ''))
    WHERE status = 'OPEN';
CREATE INDEX ix_conflict_status ON sync.conflict_case (status, created_at);
CREATE INDEX ix_conflict_record ON sync.conflict_case (sync_record_id);

GRANT SELECT, INSERT, UPDATE ON sync.conflict_case TO syncbridge_app;
GRANT SELECT, DELETE ON sync.conflict_case TO syncbridge_retention;
-- Values may hold PII (addresses): the read-only role sees everything but the value columns.
GRANT SELECT (id, case_type, sync_record_id, entity, field_group, sf_source_ts, erp_source_ts, strategy_applied,
              status, resolution, resolved_by, resolved_at, trigger_inbox_event_id, correlation_id, version,
              created_at, updated_at) ON sync.conflict_case TO syncbridge_readonly;
