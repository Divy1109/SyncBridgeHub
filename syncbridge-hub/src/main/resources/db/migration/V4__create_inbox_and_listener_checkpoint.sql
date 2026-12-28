-- V4 · ENT-01 messaging.inbox_event, ENT-20 messaging.inbox_duplicate, ENT-02 ingest.listener_checkpoint
-- (docs/10 §4, TX-01). Phase: expand.

-- ENT-01: every received event, deduplicated at the door (INV-02), processed in per-record order (ADR-0007).
CREATE TABLE messaging.inbox_event (
    id               bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    source           text        NOT NULL CHECK (source IN ('SF_CDC','SF_PLATFORM_EVENT','SF_BACKFILL','ERP_EVENT','HUB_COMMAND')),
    event_id         text        NOT NULL,
    channel          text,
    replay_id        bytea,
    entity           text        NOT NULL CHECK (entity IN ('account','opportunity','product','price','sales_order','customer')),
    entity_id        text        NOT NULL,
    event_type       text        NOT NULL CHECK (event_type IN ('CREATE','UPDATE','DELETE','UNDELETE','GAP_CREATE',
                                 'GAP_UPDATE','GAP_DELETE','GAP_UNDELETE','GAP_OVERFLOW','ORDER_SUBMITTED','SNAPSHOT',
                                 'STATUS_CHANGED','ADDRESS_CHANGED','PRODUCT_UPSERTED','PRICE_CHANGED','RESYNC')),
    source_timestamp timestamptz,
    source_version   text,
    commit_user      text,
    change_origin    text,
    changed_fields   text[],
    schema_id        text,
    payload          jsonb       NOT NULL,
    payload_hash     bytea       NOT NULL,
    correlation_id   uuid        NOT NULL,
    status           text        NOT NULL DEFAULT 'RECEIVED'
                     CHECK (status IN ('RECEIVED','NEEDS_FETCH','PROCESSED','STALE','ECHO','DUPLICATE_BUSINESS_KEY',
                                       'SKIPPED','QUARANTINED')),
    attempts         int         NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    next_attempt_at  timestamptz NOT NULL DEFAULT now(),
    claimed_by       text,
    lease_until      timestamptz,
    last_error_code  text,
    outcome_note     text        CHECK (char_length(outcome_note) <= 500),
    received_at      timestamptz NOT NULL DEFAULT now(),
    processed_at     timestamptz,
    updated_at       timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT ux_inbox_source_event UNIQUE (source, event_id)
);
CREATE INDEX ix_inbox_head ON messaging.inbox_event (entity, entity_id, id)
    WHERE status IN ('RECEIVED','NEEDS_FETCH','QUARANTINED');
CREATE INDEX ix_inbox_due ON messaging.inbox_event (next_attempt_at) WHERE status IN ('RECEIVED','NEEDS_FETCH');
CREATE INDEX ix_inbox_corr ON messaging.inbox_event (correlation_id);
CREATE INDEX ix_inbox_key ON messaging.inbox_event (entity, entity_id, id);
CREATE INDEX ix_inbox_received_brin ON messaging.inbox_event USING brin (received_at);

-- ENT-20: deliveries rejected as already stored (FR-43); insert-only, no lock on ENT-01.
CREATE TABLE messaging.inbox_duplicate (
    id             bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    source         text        NOT NULL,
    event_id       text        NOT NULL,
    entity         text        NOT NULL,
    entity_id      text        NOT NULL,
    replay_id      bytea,
    correlation_id uuid,
    received_at    timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_inbox_duplicate_key ON messaging.inbox_duplicate (entity, entity_id, received_at);
CREATE INDEX ix_inbox_duplicate_brin ON messaging.inbox_duplicate USING brin (received_at);

-- ENT-02: one row per channel, written only in TX-01, fenced by the listener lease epoch (RC-05).
CREATE TABLE ingest.listener_checkpoint (
    channel              text PRIMARY KEY,
    replay_id            bytea       NOT NULL,
    last_event_id        text,
    last_event_commit_ts timestamptz,
    last_received_at     timestamptz NOT NULL DEFAULT now(),
    subscription_state   text        NOT NULL DEFAULT 'ACTIVE'
                         CHECK (subscription_state IN ('ACTIVE','RECONNECTING','GAP_DETECTED','STOPPED')),
    leader_epoch         bigint      NOT NULL,
    updated_by           text        NOT NULL,
    updated_at           timestamptz NOT NULL DEFAULT now()
);

-- Grants (docs/10 §2): payloads immutable through column-level UPDATE; readonly never sees payloads.
GRANT SELECT, INSERT ON messaging.inbox_event TO syncbridge_app;
GRANT UPDATE (status, attempts, next_attempt_at, claimed_by, lease_until, last_error_code, outcome_note,
              processed_at, updated_at) ON messaging.inbox_event TO syncbridge_app;
GRANT SELECT, INSERT ON messaging.inbox_duplicate TO syncbridge_app;
GRANT SELECT, INSERT, UPDATE ON ingest.listener_checkpoint TO syncbridge_app;

GRANT SELECT, DELETE ON messaging.inbox_event, messaging.inbox_duplicate TO syncbridge_retention;

GRANT SELECT (id, source, event_id, channel, replay_id, entity, entity_id, event_type, source_timestamp,
              source_version, commit_user, change_origin, changed_fields, schema_id, payload_hash, correlation_id,
              status, attempts, next_attempt_at, claimed_by, lease_until, last_error_code, outcome_note, received_at,
              processed_at, updated_at) ON messaging.inbox_event TO syncbridge_readonly;
GRANT SELECT ON messaging.inbox_duplicate, ingest.listener_checkpoint TO syncbridge_readonly;
