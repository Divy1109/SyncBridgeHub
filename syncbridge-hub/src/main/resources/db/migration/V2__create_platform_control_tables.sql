-- V2 · Platform control tables: ENT-03 leader_lease, ENT-17 flow_control, ENT-18 audit_event, ENT-19 ops_command
-- (docs/10 §4). Phase: expand.

-- ENT-03: singleton leadership with a fencing epoch (WF-15, CR-01, RC-05).
CREATE TABLE platform.leader_lease (
    lease_name  text        PRIMARY KEY
                CHECK (lease_name IN ('listener','reconciler','retention','saga-sweeper','dlq-ingestor','governor-refresh')),
    holder      text        NOT NULL,
    epoch       bigint      NOT NULL DEFAULT 1,
    acquired_at timestamptz NOT NULL DEFAULT now(),
    renewed_at  timestamptz NOT NULL DEFAULT now(),
    expires_at  timestamptz NOT NULL
);

-- ENT-17: operator pause/resume per flow (WF-13, FR-33).
CREATE TABLE platform.flow_control (
    flow_id    text        PRIMARY KEY
               CHECK (flow_id IN ('inbox-processing','order-saga','erp-dispatch','erp-event-intake','sf-write',
                                  'reconciliation-repair','backfill')),
    state      text        NOT NULL DEFAULT 'RUNNING' CHECK (state IN ('RUNNING','PAUSED')),
    reason     text,
    changed_by text        NOT NULL DEFAULT 'migration',
    changed_at timestamptz NOT NULL DEFAULT now(),
    version    bigint      NOT NULL DEFAULT 0,
    CONSTRAINT ck_flow_paused_reason CHECK (state <> 'PAUSED' OR reason IS NOT NULL)
);

-- ENT-18: append-only audit of operator and system actions (FR-36, INV-11).
CREATE TABLE platform.audit_event (
    id             bigint      GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    occurred_at    timestamptz NOT NULL DEFAULT now(),
    actor_type     text        NOT NULL CHECK (actor_type IN ('USER','SYSTEM')),
    actor_id       text,
    actor_name     text,
    actor_role     text,
    action         text        NOT NULL,
    target_type    text        NOT NULL,
    target_id      text        NOT NULL,
    reason         text,
    before         jsonb,
    after          jsonb,
    outcome        text        NOT NULL CHECK (outcome IN ('SUCCEEDED','REJECTED','FAILED')),
    request_id     uuid,
    correlation_id uuid
);
CREATE INDEX ix_audit_target ON platform.audit_event (target_type, target_id, occurred_at);
CREATE INDEX ix_audit_time ON platform.audit_event (occurred_at);
CREATE INDEX ix_audit_corr ON platform.audit_event (correlation_id);

-- ENT-19: idempotency for ops-api mutations (RC-09, TX-09).
CREATE TABLE platform.ops_command (
    principal       text        NOT NULL,
    idempotency_key uuid        NOT NULL,
    endpoint        text        NOT NULL,
    request_hash    bytea       NOT NULL,
    status          text        NOT NULL DEFAULT 'IN_PROGRESS' CHECK (status IN ('IN_PROGRESS','COMPLETED','FAILED')),
    response_status int,
    response_body   jsonb,
    created_at      timestamptz NOT NULL DEFAULT now(),
    completed_at    timestamptz,
    expires_at      timestamptz NOT NULL DEFAULT now() + interval '24 hours',
    PRIMARY KEY (principal, idempotency_key)
);
CREATE INDEX ix_ops_command_expiry ON platform.ops_command (expires_at);
