package dev.syncbridge.platform.api;

import java.util.UUID;

/**
 * Published (as an application event) when a backfill run completes, so the reconciler can follow it with a
 * {@code POST_BACKFILL} run (WF-11 trigger) without the ingest and recon modules depending on each other (ADR-0018).
 */
public record BackfillCompleted(UUID runId, String entity) {
}
