package dev.syncbridge.ingest.api;

import dev.syncbridge.platform.api.AuditActor;
import java.time.Instant;
import java.util.UUID;

/** API-03 (UC-10): an operator's backfill of an entity over a window; joins the caller's transaction. */
public interface BackfillRequests {

    /**
     * Opens a PENDING {@code OPERATOR} run; {@code 409 already-running} when the entity has an active run;
     * {@code 400} unless {@code windowStart < windowEnd ≤ now}, the window is at most 30 days and the entity is
     * {@code account} or {@code opportunity}. Audit {@code BACKFILL_REQUESTED}. Returns the run's ID.
     */
    UUID request(String entity, Instant windowStart, Instant windowEnd, String reason, AuditActor actor);
}
