-- V9 · ENT-11: an operator retry (API-13) adds a step attempt that re-sends the step's command with the same
-- command_id, so the ERP's idempotency record answers it (docs/11 API-13). command_id is unique per attempt, not per
-- row. Phase: expand (no data change; every existing row stays valid).
DROP INDEX saga.ux_step_command;
CREATE UNIQUE INDEX ux_step_command ON saga.saga_step_log (command_id, attempt) WHERE command_id IS NOT NULL;
