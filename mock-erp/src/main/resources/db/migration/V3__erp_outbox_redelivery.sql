-- V3 · ERPADM-06: an event may be queued again as copies (docs/12 §3.2, UC-16). Copy 0 is the original; each copy has
-- its own SQS deduplication ID so the FIFO queue delivers it again, as a real redelivery would.
ALTER TABLE erp.erp_outbox DROP CONSTRAINT erp_outbox_event_id_key;
ALTER TABLE erp.erp_outbox ADD COLUMN copy_no int NOT NULL DEFAULT 0 CHECK (copy_no BETWEEN 0 AND 100);
CREATE UNIQUE INDEX ux_erp_outbox_event_copy ON erp.erp_outbox (event_id, copy_no);
