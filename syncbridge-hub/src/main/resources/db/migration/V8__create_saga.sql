-- V8 · ENT-10 saga.saga_instance, ENT-11 saga.saga_step_log (docs/10 §4, WF-03, WF-04, ADR-0004). Phase: expand.

CREATE TABLE saga.saga_instance (
    id                    uuid        PRIMARY KEY,
    saga_type             text        NOT NULL CHECK (saga_type IN ('ORDER')),
    business_key          text        NOT NULL,
    status                text        NOT NULL DEFAULT 'STARTED'
                                      CHECK (status IN ('STARTED', 'RUNNING', 'COMPENSATING', 'COMPLETED',
                                                        'COMPENSATED', 'NEEDS_ATTENTION')),
    current_step          text        CHECK (current_step IN ('ENSURE_CUSTOMER', 'CREATE_ORDER', 'RESERVE_STOCK',
                                                              'CONFIRM_ORDER', 'WRITE_BACK', 'RELEASE_STOCK',
                                                              'CANCEL_ORDER', 'WRITE_BACK_FAILURE')),
    pivot_passed          boolean     NOT NULL DEFAULT false,
    context               jsonb       NOT NULL,
    failure_reason        text        CHECK (char_length(failure_reason) <= 2000),
    attention_reason      text        CHECK (char_length(attention_reason) <= 2000),
    step_deadline_at      timestamptz,
    correlation_id        uuid        NOT NULL,
    source_inbox_event_id bigint      NOT NULL,
    version               bigint      NOT NULL DEFAULT 0,
    started_at            timestamptz NOT NULL DEFAULT now(),
    completed_at          timestamptz,
    created_at            timestamptz NOT NULL DEFAULT now(),
    updated_at            timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT ck_saga_no_compensation_after_pivot CHECK (status <> 'COMPENSATING' OR NOT pivot_passed),
    -- exactly one saga per Opportunity, ever (BR-01, FR-16)
    CONSTRAINT ux_saga_business UNIQUE (saga_type, business_key)
);
CREATE INDEX ix_saga_state ON saga.saga_instance (status, updated_at);
CREATE INDEX ix_saga_deadline ON saga.saga_instance (step_deadline_at)
    WHERE status IN ('STARTED', 'RUNNING', 'COMPENSATING');
CREATE INDEX ix_saga_correlation ON saga.saga_instance (correlation_id);

CREATE TABLE saga.saga_step_log (
    id              bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    saga_id         uuid        NOT NULL REFERENCES saga.saga_instance (id) ON DELETE CASCADE,
    step            text        NOT NULL CHECK (step IN ('ENSURE_CUSTOMER', 'CREATE_ORDER', 'RESERVE_STOCK',
                                                         'CONFIRM_ORDER', 'WRITE_BACK', 'RELEASE_STOCK',
                                                         'CANCEL_ORDER', 'WRITE_BACK_FAILURE')),
    attempt         int         NOT NULL DEFAULT 1 CHECK (attempt >= 1),
    status          text        NOT NULL DEFAULT 'PENDING'
                                CHECK (status IN ('PENDING', 'DISPATCHED', 'SUCCEEDED', 'FAILED_RETRYABLE',
                                                  'FAILED_PERMANENT', 'IGNORED_LATE')),
    command_id      uuid,
    request_summary jsonb,
    result          jsonb,
    error_code      text,
    error_detail    text        CHECK (char_length(error_detail) <= 2000),
    dispatched_at   timestamptz,
    completed_at    timestamptz,
    created_at      timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT ux_step_attempt UNIQUE (saga_id, step, attempt)
);
CREATE UNIQUE INDEX ux_step_command ON saga.saga_step_log (command_id) WHERE command_id IS NOT NULL;

GRANT SELECT, INSERT, UPDATE ON saga.saga_instance, saga.saga_step_log TO syncbridge_app;
GRANT SELECT, DELETE ON saga.saga_instance, saga.saga_step_log TO syncbridge_retention;
GRANT SELECT (id, saga_type, business_key, status, current_step, pivot_passed, failure_reason, attention_reason,
              step_deadline_at, correlation_id, source_inbox_event_id, version, started_at, completed_at, created_at,
              updated_at) ON saga.saga_instance TO syncbridge_readonly;
GRANT SELECT (id, saga_id, step, attempt, status, command_id, error_code, dispatched_at, completed_at, created_at)
    ON saga.saga_step_log TO syncbridge_readonly;
