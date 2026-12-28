-- API-35 (T-6.4): the GLOBAL budget row's version for the share change's expectedVersion check. Only a share change
-- bumps it; refills and observations do not, so a concurrent refresh never makes an operator's change conflict.
ALTER TABLE salesforce.api_budget ADD COLUMN version bigint NOT NULL DEFAULT 0;
COMMENT ON COLUMN salesforce.api_budget.version IS 'Bumped by API-35 only (GLOBAL row)';
