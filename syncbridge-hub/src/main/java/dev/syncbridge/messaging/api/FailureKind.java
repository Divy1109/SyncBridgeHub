package dev.syncbridge.messaging.api;

/** ENT-13 {@code source_kind}. */
public enum FailureKind {
    INBOX_EVENT, OUTBOX_EVENT, ERP_COMMAND, ERP_EVENT, SF_WRITE, SAGA_STEP, BACKFILL, RECON_REPAIR
}
