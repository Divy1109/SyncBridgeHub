package dev.syncbridge.sync.api;

import dev.syncbridge.platform.api.AuditActor;
import dev.syncbridge.platform.api.DryRun;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** Operator actions of the sync module (API-07, API-23, API-25); each joins the caller's transaction and audits. */
public interface SyncActions {

    /** API-07 response. */
    record Resync(long inboxEventId, String status, @Nullable Long blockedBy) {
    }

    /**
     * API-07: a {@code HUB_COMMAND}/{@code RESYNC} inbox row for the record's key, processed in order after earlier
     * events; the gap fetcher re-reads the record from Salesforce (REPAIR lane) and stores it as a snapshot that the
     * normal policy rules apply. {@code ERP_TO_SF} is {@code 409 invalid-state} in v1: a reconciliation run repairs
     * ERP-owned drift (API-26).
     */
    Resync resync(UUID recordId, String direction, String reason, AuditActor actor);

    /** The resync API-10 queues after a skip, when the key belongs to a Salesforce record; null otherwise. */
    @Nullable Resync resyncAfterSkip(String source, String entity, String entityId, String reason, AuditActor actor);

    DryRun previewResync(UUID recordId, String direction);

    /** API-23; returns the case's ID. */
    UUID resolveConflict(UUID caseId, String resolution, @Nullable Map<String, @Nullable String> customValues,
                         String reason, long expectedVersion, AuditActor actor);

    DryRun previewResolution(UUID caseId, String resolution, @Nullable Long expectedVersion);

    /** API-25; values as docs/11 names them ({@code LAST_WRITER_WINS}, {@code SALESFORCE}, {@code BIDIRECTIONAL}). */
    void changePolicy(String entity, String fieldGroup, String strategy, @Nullable String sourceOfTruth,
                      String direction, int skewToleranceMs, boolean enabled, String reason, long expectedVersion,
                      AuditActor actor);
}
