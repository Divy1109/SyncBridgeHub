package dev.syncbridge.recon.api;

import dev.syncbridge.platform.api.AuditActor;
import dev.syncbridge.platform.api.DryRun;
import java.util.List;
import java.util.UUID;

/** Operator actions on reconciliation (API-26, API-30, API-31). */
public interface ReconActions {

    /** API-30 outcome: the diff's status after the request and what happened. */
    record Repair(UUID id, String status, String result) {
    }

    /**
     * API-26: opens an {@code OPERATOR} run in the caller's transaction ({@code 409 already-running} when one is
     * RUNNING) and runs it after commit on a background thread. Audit {@code RECONCILIATION_REQUESTED}.
     */
    UUID requestRun(List<String> scope, String reason, AuditActor actor);

    /**
     * API-30: re-reads both sides and queues the repair (outside any transaction: it calls Salesforce and the ERP);
     * audit {@code DIFF_REPAIR_REQUESTED}.
     */
    Repair repair(UUID diffId, String reason, AuditActor actor);

    /** API-31: {@code OPEN → DISMISSED}, in the caller's transaction; audit {@code DIFF_DISMISSED}. */
    void dismiss(UUID diffId, String reason, AuditActor actor);

    DryRun previewRepair(UUID diffId);
}
