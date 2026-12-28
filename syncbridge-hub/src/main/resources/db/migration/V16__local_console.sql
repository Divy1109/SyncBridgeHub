-- CT-1.3/1.9. Existing system and historical entries have no token issuer.
ALTER TABLE platform.audit_event ADD COLUMN issuer text;
CREATE TABLE salesforce.console_charge (
    org_id text NOT NULL,
    request_id uuid NOT NULL,
    charged_at timestamptz NOT NULL DEFAULT clock_timestamp(),
    reported boolean NOT NULL DEFAULT false,
    PRIMARY KEY (org_id, request_id)
);
CREATE INDEX console_window ON salesforce.console_charge (org_id, charged_at);
GRANT SELECT, INSERT, UPDATE, DELETE ON salesforce.console_charge TO syncbridge_app;
