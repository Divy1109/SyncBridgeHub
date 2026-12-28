-- V1 · Mock ERP schema ERP-01–ERP-10 (docs/10 §5). Database `erp`, owned by erp_app. Phase: expand.
-- Sequences start where the worked example's IDs are (C-000045, SO-000123, R-000077) so demo output matches docs.
CREATE SCHEMA IF NOT EXISTS erp;

CREATE SEQUENCE erp.customer_seq START 45;
CREATE SEQUENCE erp.order_seq START 123;
CREATE SEQUENCE erp.reservation_seq START 77;

-- ERP-01
CREATE TABLE erp.customer (
    id                   text PRIMARY KEY,
    external_ref         text        NOT NULL UNIQUE,
    name                 text        NOT NULL,
    shipping_street      text,
    shipping_city        text,
    shipping_state       text,
    shipping_postal_code text,
    shipping_country     char(2),
    version              bigint      NOT NULL DEFAULT 1,
    created_at           timestamptz NOT NULL DEFAULT now(),
    updated_at           timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_customer_updated ON erp.customer (updated_at, id);

-- ERP-02
CREATE TABLE erp.product (
    id         text PRIMARY KEY,
    sku        text        NOT NULL UNIQUE,
    name       text        NOT NULL,
    active     boolean     NOT NULL DEFAULT true,
    version    bigint      NOT NULL DEFAULT 1,
    updated_at timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_product_updated ON erp.product (updated_at, id);

-- ERP-03
CREATE TABLE erp.price (
    id               bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    product_id       text        NOT NULL REFERENCES erp.product (id),
    currency         char(3)     NOT NULL,
    list_price_minor bigint      NOT NULL CHECK (list_price_minor >= 0),
    version          bigint      NOT NULL DEFAULT 1,
    updated_at       timestamptz NOT NULL DEFAULT now(),
    UNIQUE (product_id, currency)
);
CREATE INDEX ix_price_updated ON erp.price (updated_at, id);

-- ERP-04 (INV-08: never over-reserved)
CREATE TABLE erp.stock_item (
    product_id text PRIMARY KEY REFERENCES erp.product (id),
    on_hand    int         NOT NULL,
    reserved   int         NOT NULL DEFAULT 0,
    version    bigint      NOT NULL DEFAULT 1,
    updated_at timestamptz NOT NULL DEFAULT now(),
    CHECK (on_hand >= 0 AND reserved >= 0 AND reserved <= on_hand)
);

-- ERP-05
CREATE TABLE erp.sales_order (
    id                   text PRIMARY KEY,
    external_ref         text        NOT NULL UNIQUE,
    customer_id          text        NOT NULL REFERENCES erp.customer (id),
    status               text        NOT NULL DEFAULT 'CREATED'
                         CHECK (status IN ('CREATED','CONFIRMED','PICKING','SHIPPED','DELIVERED','CANCELLED')),
    currency             char(3)     NOT NULL,
    total_minor          bigint      NOT NULL CHECK (total_minor >= 0),
    shipping_street      text,
    shipping_city        text,
    shipping_state       text,
    shipping_postal_code text,
    shipping_country     char(2),
    version              bigint      NOT NULL DEFAULT 1,
    created_at           timestamptz NOT NULL DEFAULT now(),
    updated_at           timestamptz NOT NULL DEFAULT now()
);
CREATE INDEX ix_order_updated ON erp.sales_order (updated_at, id);

-- ERP-06 (INV-09: totals equal the sum of lines)
CREATE TABLE erp.order_line (
    id               bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    order_id         text   NOT NULL REFERENCES erp.sales_order (id) ON DELETE CASCADE,
    line_no          int    NOT NULL,
    product_id       text   NOT NULL REFERENCES erp.product (id),
    sku              text   NOT NULL,
    quantity         int    NOT NULL CHECK (quantity >= 1),
    unit_price_minor bigint NOT NULL CHECK (unit_price_minor >= 0),
    line_total_minor bigint NOT NULL,
    UNIQUE (order_id, line_no),
    CHECK (line_total_minor = quantity * unit_price_minor)
);

-- ERP-07
CREATE TABLE erp.reservation (
    id          text PRIMARY KEY,
    order_id    text        NOT NULL UNIQUE REFERENCES erp.sales_order (id),
    status      text        NOT NULL DEFAULT 'HELD' CHECK (status IN ('HELD','RELEASED','CONSUMED')),
    lines       jsonb       NOT NULL,
    created_at  timestamptz NOT NULL DEFAULT now(),
    released_at timestamptz
);

-- ERP-08: stored first responses per Idempotency-Key (30 days)
CREATE TABLE erp.idempotency_record (
    idempotency_key uuid PRIMARY KEY,
    endpoint        text        NOT NULL,
    request_hash    bytea       NOT NULL,
    response_status int         NOT NULL,
    response_body   jsonb,
    created_at      timestamptz NOT NULL DEFAULT now(),
    expires_at      timestamptz NOT NULL DEFAULT now() + interval '30 days'
);
CREATE INDEX ix_idempotency_expiry ON erp.idempotency_record (expires_at);

-- ERP-09: the ERP's own outbox to syncbridge-erp-events.fifo
CREATE TABLE erp.erp_outbox (
    id           bigint GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
    event_id     uuid        NOT NULL UNIQUE,
    event_type   text        NOT NULL,
    group_id     text        NOT NULL,
    payload      jsonb       NOT NULL,
    created_at   timestamptz NOT NULL DEFAULT now(),
    published_at timestamptz,
    attempts     int         NOT NULL DEFAULT 0
);
CREATE INDEX ix_erp_outbox_pending ON erp.erp_outbox (group_id, id) WHERE published_at IS NULL;

-- ERP-10: chaos rules (FR-41). `seed` makes probabilistic rules deterministic in tests.
CREATE TABLE erp.fault_rule (
    id               uuid PRIMARY KEY,
    endpoint_pattern text          NOT NULL,
    http_method      text          NOT NULL,
    fault_type       text          NOT NULL CHECK (fault_type IN ('HTTP_500','HTTP_503','HTTP_429','TIMEOUT','DELAY',
                                                                  'DUPLICATE_EVENT','OUT_OF_ORDER_EVENT','COMMIT_THEN_DROP')),
    probability      numeric(4,3)  NOT NULL DEFAULT 1 CHECK (probability BETWEEN 0 AND 1),
    delay_ms         int           NOT NULL DEFAULT 0 CHECK (delay_ms >= 0),
    remaining_count  int           CHECK (remaining_count IS NULL OR remaining_count >= 0),
    seed             bigint,
    active           boolean       NOT NULL DEFAULT true,
    created_at       timestamptz   NOT NULL DEFAULT now(),
    expires_at       timestamptz
);
