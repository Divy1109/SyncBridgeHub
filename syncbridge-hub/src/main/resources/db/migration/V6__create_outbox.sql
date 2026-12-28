-- V6 · ENT-12 messaging.outbox_event (docs/10 §4, TX-04, ADR-0002). Phase: expand.

CREATE TABLE messaging.outbox_event (
    id               bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    message_id       uuid        NOT NULL,
    command_id       uuid        NOT NULL,
    destination      text        NOT NULL CHECK (destination IN ('ERP_COMMANDS', 'ERP_EVENTS')),
    message_type     text        NOT NULL,
    message_group_id text        NOT NULL,
    aggregate_type   text        NOT NULL,
    aggregate_id     text        NOT NULL,
    payload          jsonb       NOT NULL,
    correlation_id   uuid        NOT NULL,
    causation_ref    text,
    published_at     timestamptz,
    sqs_message_id   text,
    attempts         int         NOT NULL DEFAULT 0 CHECK (attempts >= 0),
    next_attempt_at  timestamptz NOT NULL DEFAULT now(),
    claimed_by       text,
    lease_until      timestamptz,
    last_error       text        CHECK (char_length(last_error) <= 2000),
    created_at       timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT ux_outbox_message UNIQUE (message_id)
);
-- head-of-group claims and the age metric only look at unpublished rows
CREATE INDEX ix_outbox_pending ON messaging.outbox_event (message_group_id, id) WHERE published_at IS NULL;
CREATE INDEX ix_outbox_age ON messaging.outbox_event (created_at) WHERE published_at IS NULL;
CREATE INDEX ix_outbox_command ON messaging.outbox_event (command_id);

-- Payloads are immutable: the app may update only the delivery columns.
GRANT SELECT, INSERT ON messaging.outbox_event TO syncbridge_app;
GRANT UPDATE (published_at, sqs_message_id, attempts, next_attempt_at, claimed_by, lease_until, last_error)
    ON messaging.outbox_event TO syncbridge_app;
GRANT SELECT, DELETE ON messaging.outbox_event TO syncbridge_retention;
GRANT SELECT (id, message_id, command_id, destination, message_type, message_group_id, aggregate_type, aggregate_id,
              correlation_id, causation_ref, published_at, sqs_message_id, attempts, next_attempt_at, claimed_by,
              lease_until, last_error, created_at) ON messaging.outbox_event TO syncbridge_readonly;
