-- V10 · ENT-14 messaging.dlq_message (docs/10 §4, WF-12, RC-12). A poison body that is not JSON is stored as
-- {"unparsed": "<text>"} so the column stays jsonb. Phase: expand.
CREATE TABLE messaging.dlq_message (
    id                       uuid        PRIMARY KEY,
    queue_name               text        NOT NULL CHECK (queue_name IN ('syncbridge-erp-commands-dlq.fifo',
                                                                        'syncbridge-erp-events-dlq.fifo')),
    sqs_message_id           text        NOT NULL,
    message_group_id         text,
    deduplication_id         text,
    message_type             text,
    command_id               uuid,
    body                     jsonb       NOT NULL,
    attributes               jsonb       NOT NULL DEFAULT '{}',
    last_failure_code        text,
    status                   text        NOT NULL DEFAULT 'NEW'
                                         CHECK (status IN ('NEW', 'REPLAY_REQUESTED', 'REPLAYED', 'REPLAYED_STALE',
                                                           'DISCARDED')),
    replay_outbox_message_id uuid,
    actioned_by              text,
    action_reason            text        CHECK (action_reason IS NULL OR char_length(action_reason) BETWEEN 10 AND 500),
    actioned_at              timestamptz,
    correlation_id           uuid,
    version                  bigint      NOT NULL DEFAULT 0,
    ingested_at              timestamptz NOT NULL DEFAULT now(),
    updated_at               timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT ux_dlq_message UNIQUE (queue_name, sqs_message_id)
);
CREATE INDEX ix_dlq_status ON messaging.dlq_message (status, ingested_at);

GRANT SELECT, INSERT ON messaging.dlq_message TO syncbridge_app;
GRANT UPDATE (status, replay_outbox_message_id, actioned_by, action_reason, actioned_at, last_failure_code, version,
              updated_at) ON messaging.dlq_message TO syncbridge_app;
GRANT SELECT, DELETE ON messaging.dlq_message TO syncbridge_retention;
GRANT SELECT (id, queue_name, sqs_message_id, message_group_id, message_type, command_id, last_failure_code, status,
              replay_outbox_message_id, actioned_by, actioned_at, correlation_id, version, ingested_at, updated_at)
    ON messaging.dlq_message TO syncbridge_readonly;
