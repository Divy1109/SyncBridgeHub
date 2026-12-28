-- V7 · ENT-08 sfwriter.sf_write_request (docs/10 §4, WF-08, TX-07, FR-25, FR-27). Phase: expand.

CREATE TABLE sfwriter.sf_write_request (
    id                bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    sobject           text        NOT NULL CHECK (sobject IN ('Account', 'Opportunity', 'Product2', 'PricebookEntry')),
    operation         text        NOT NULL CHECK (operation IN ('UPDATE', 'UPSERT')),
    external_id_field text,
    record_key        text        NOT NULL,
    fields            jsonb       NOT NULL,
    lane              text        NOT NULL CHECK (lane IN ('LIVE', 'REPAIR', 'BACKFILL')),
    origins           jsonb       NOT NULL DEFAULT '[]',
    status            text        NOT NULL DEFAULT 'PENDING'
                                  CHECK (status IN ('PENDING', 'IN_FLIGHT', 'SUCCEEDED', 'FAILED')),
    attempts          int         NOT NULL DEFAULT 0 CHECK (attempts BETWEEN 0 AND 8),
    next_attempt_at   timestamptz NOT NULL DEFAULT now(),
    batch_id          uuid,
    claimed_by        text,
    lease_until       timestamptz,
    sf_error_code     text,
    sf_error_message  text        CHECK (char_length(sf_error_message) <= 2000),
    correlation_id    uuid        NOT NULL,
    created_at        timestamptz NOT NULL DEFAULT now(),
    updated_at        timestamptz NOT NULL DEFAULT now(),
    completed_at      timestamptz,
    CONSTRAINT ck_write_upsert_key CHECK (operation <> 'UPSERT' OR external_id_field IS NOT NULL)
);
-- coalescing (FR-27): at most one pending request per record
CREATE UNIQUE INDEX ux_write_pending ON sfwriter.sf_write_request (sobject, record_key) WHERE status = 'PENDING';
CREATE INDEX ix_write_due ON sfwriter.sf_write_request (lane, next_attempt_at, id) WHERE status = 'PENDING';
-- the writer skips keys already in flight (CR-05: per-record order)
CREATE INDEX ix_write_in_flight ON sfwriter.sf_write_request (sobject, record_key) WHERE status = 'IN_FLIGHT';

-- DELETE: a request whose lease expired is merged into the newer pending request of its record and removed.
GRANT SELECT, INSERT, UPDATE, DELETE ON sfwriter.sf_write_request TO syncbridge_app;
GRANT SELECT, DELETE ON sfwriter.sf_write_request TO syncbridge_retention;
GRANT SELECT (id, sobject, operation, external_id_field, record_key, lane, origins, status, attempts, next_attempt_at,
              batch_id, claimed_by, lease_until, sf_error_code, sf_error_message, correlation_id, created_at,
              updated_at, completed_at) ON sfwriter.sf_write_request TO syncbridge_readonly;
