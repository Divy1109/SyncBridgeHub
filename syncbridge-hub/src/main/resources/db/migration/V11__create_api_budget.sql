-- ENT-09 salesforce.api_budget (ADR-0011): one GLOBAL row with the governor state and the observed org usage, and one
-- token bucket per lane. Refill rates start from a 100,000-call org at a 50% share over 24 h and are recomputed from
-- every Sforce-Limit-Info header (docs/13 §4.4). Four rows, seeded here; never purged.
CREATE TABLE salesforce.api_budget (
    lane              text          PRIMARY KEY CHECK (lane IN ('GLOBAL', 'LIVE', 'REPAIR', 'BACKFILL')),
    tokens            numeric(12,3) CHECK (tokens >= 0),
    capacity          numeric(12,3),
    refill_per_second numeric(12,6) CHECK (refill_per_second >= 0),
    share_percent     smallint      DEFAULT 50 CHECK (share_percent BETWEEN 1 AND 90),
    state             text          DEFAULT 'NORMAL'
                                    CHECK (state IN ('NORMAL', 'LIVE_ONLY', 'WRITES_PAUSED', 'LIMIT_PAUSED')),
    paused_until      timestamptz,
    observed_used     integer,
    observed_max      integer,
    observed_at       timestamptz,
    hub_calls_window  integer       NOT NULL DEFAULT 0,
    updated_at        timestamptz   NOT NULL DEFAULT now(),
    CONSTRAINT ck_budget_lane_row CHECK (lane = 'GLOBAL'
        OR (tokens IS NOT NULL AND capacity IS NOT NULL AND refill_per_second IS NOT NULL)),
    CONSTRAINT ck_budget_global_row CHECK (lane <> 'GLOBAL' OR (share_percent IS NOT NULL AND state IS NOT NULL)),
    CONSTRAINT ck_budget_pause CHECK (lane <> 'GLOBAL' OR state <> 'LIMIT_PAUSED' OR paused_until IS NOT NULL)
);

INSERT INTO salesforce.api_budget (lane, tokens, capacity, refill_per_second, share_percent, state) VALUES
    ('GLOBAL',   NULL, NULL, NULL, 50, 'NORMAL'),
    ('LIVE',     200,  200,  0.347222, NULL, NULL),
    ('REPAIR',   100,  100,  0.144676, NULL, NULL),
    ('BACKFILL', 50,   50,   0.086806, NULL, NULL);

GRANT SELECT, UPDATE ON salesforce.api_budget TO syncbridge_app;
GRANT SELECT ON salesforce.api_budget TO syncbridge_readonly;
