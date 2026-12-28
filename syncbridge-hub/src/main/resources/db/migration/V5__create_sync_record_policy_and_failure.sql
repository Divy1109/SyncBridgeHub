-- V5 · ENT-13 messaging.message_failure, ENT-05 sync.sync_record, ENT-06 sync.field_policy with seed rows
-- (docs/10 §4, TX-03, TX-08). Phase: expand.

CREATE TABLE messaging.message_failure (
    id             bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    source_kind    text        NOT NULL CHECK (source_kind IN ('INBOX_EVENT', 'OUTBOX_EVENT', 'ERP_COMMAND', 'ERP_EVENT',
                                                               'SF_WRITE', 'SAGA_STEP', 'BACKFILL', 'RECON_REPAIR')),
    source_ref     text        NOT NULL,
    attempt        int         NOT NULL CHECK (attempt >= 0),
    error_class    text        NOT NULL CHECK (error_class IN ('RETRYABLE', 'PERMANENT', 'POISON')),
    error_code     text        NOT NULL,
    error_message  text        CHECK (char_length(error_message) <= 2000),
    exception_type text,
    correlation_id uuid,
    occurred_at    timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_failure_source ON messaging.message_failure (source_kind, source_ref);
CREATE INDEX ix_failure_occurred_brin ON messaging.message_failure USING brin (occurred_at);

CREATE TABLE sync.sync_record (
    id                  uuid        PRIMARY KEY,
    entity              text        NOT NULL CHECK (entity IN ('account', 'opportunity', 'product', 'price')),
    sf_id               text        CHECK (sf_id IS NULL OR char_length(sf_id) = 18),
    erp_id              text,
    status              text        NOT NULL DEFAULT 'ACTIVE'
                                    CHECK (status IN ('PENDING_LINK', 'ACTIVE', 'SF_DELETED', 'ERP_DISCONTINUED')),
    canonical_hash      bytea,
    group_state         jsonb       NOT NULL DEFAULT '{}',
    sf_version          text,
    erp_version         bigint,
    version             bigint      NOT NULL DEFAULT 0,
    last_synced_at      timestamptz,
    last_correlation_id uuid,
    created_at          timestamptz NOT NULL DEFAULT now(),
    updated_at          timestamptz NOT NULL DEFAULT now(),
    CONSTRAINT ck_sync_has_an_id CHECK (sf_id IS NOT NULL OR erp_id IS NOT NULL)
);
CREATE UNIQUE INDEX ux_sync_sf ON sync.sync_record (entity, sf_id) WHERE sf_id IS NOT NULL;
CREATE UNIQUE INDEX ux_sync_erp ON sync.sync_record (entity, erp_id) WHERE erp_id IS NOT NULL;

CREATE TABLE sync.field_policy (
    entity            text        NOT NULL,
    field_group       text        NOT NULL,
    fields            text[]      NOT NULL CHECK (cardinality(fields) >= 1),
    strategy          text        NOT NULL CHECK (strategy IN ('SOURCE_OF_TRUTH', 'LAST_WRITER_WINS', 'MANUAL_REVIEW')),
    source_of_truth   text        CHECK (source_of_truth IN ('SALESFORCE', 'ERP')),
    direction         text        NOT NULL DEFAULT 'BIDIRECTIONAL'
                                  CHECK (direction IN ('BIDIRECTIONAL', 'SF_TO_ERP', 'ERP_TO_SF')),
    skew_tolerance_ms int         NOT NULL DEFAULT 2000 CHECK (skew_tolerance_ms BETWEEN 0 AND 60000),
    enabled           boolean     NOT NULL DEFAULT true,
    version           bigint      NOT NULL DEFAULT 0,
    updated_by        text        NOT NULL DEFAULT 'migration',
    created_at        timestamptz NOT NULL DEFAULT now(),
    updated_at        timestamptz NOT NULL DEFAULT now(),
    PRIMARY KEY (entity, field_group),
    CONSTRAINT ck_policy_source CHECK (strategy <> 'SOURCE_OF_TRUTH' OR source_of_truth IS NOT NULL)
);

INSERT INTO sync.field_policy (entity, field_group, fields, strategy, source_of_truth, direction) VALUES
    ('account', 'name', ARRAY['name'], 'SOURCE_OF_TRUTH', 'SALESFORCE', 'SF_TO_ERP'),
    ('account', 'shipping_address', ARRAY['street', 'city', 'state', 'postal_code', 'country'], 'LAST_WRITER_WINS',
     NULL, 'BIDIRECTIONAL'),
    ('product', 'core', ARRAY['sku', 'name', 'active'], 'SOURCE_OF_TRUTH', 'ERP', 'ERP_TO_SF'),
    ('price', 'list_price', ARRAY['currency', 'list_price_minor'], 'SOURCE_OF_TRUTH', 'ERP', 'ERP_TO_SF'),
    ('opportunity', 'erp_status', ARRAY['erp_order_id', 'erp_order_status'], 'SOURCE_OF_TRUTH', 'ERP', 'ERP_TO_SF');

-- Failure history is append-only; the sync map is never deleted (docs/10 §8).
GRANT SELECT, INSERT ON messaging.message_failure TO syncbridge_app;
GRANT SELECT, INSERT, UPDATE ON sync.sync_record TO syncbridge_app;
GRANT SELECT, UPDATE ON sync.field_policy TO syncbridge_app;
GRANT SELECT, DELETE ON messaging.message_failure TO syncbridge_retention;
GRANT SELECT ON messaging.message_failure, sync.field_policy TO syncbridge_readonly;
GRANT SELECT (id, entity, sf_id, erp_id, status, canonical_hash, sf_version, erp_version, version, last_synced_at,
              last_correlation_id, created_at, updated_at) ON sync.sync_record TO syncbridge_readonly;
