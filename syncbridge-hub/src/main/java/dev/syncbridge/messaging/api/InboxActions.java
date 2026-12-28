package dev.syncbridge.messaging.api;

import dev.syncbridge.platform.api.AuditActor;
import dev.syncbridge.platform.api.DryRun;

/** Operator actions on quarantined inbox events (API-09, API-10, FR-38); each joins the caller's transaction. */
public interface InboxActions {

    /** The skipped event's key, for the resync API-10 queues. */
    record Skipped(String source, String entity, String entityId) {
    }

    /** {@code QUARANTINED → RECEIVED}, attempts 0, due now; audit {@code INBOX_EVENT_RETRIED}. */
    void retry(long id, String reason, AuditActor actor);

    /** {@code QUARANTINED → SKIPPED}; audit {@code INBOX_EVENT_SKIPPED}. Later events of the key are then applied. */
    Skipped skip(long id, String reason, AuditActor actor);

    DryRun previewRetry(long id);

    DryRun previewSkip(long id);
}
