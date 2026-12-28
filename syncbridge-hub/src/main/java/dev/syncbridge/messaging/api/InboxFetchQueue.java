package dev.syncbridge.messaging.api;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * Gap events waiting for a fetch (ENT-01 {@code NEEDS_FETCH}, docs/12 §2.3). The ingest gap fetcher claims them,
 * reads the record from Salesforce outside any transaction, stores the snapshot as a new {@code SF_BACKFILL} row and
 * closes the gap row in the same transaction. A gap row keeps blocking its key until it is closed (CR-02).
 */
public interface InboxFetchQueue {

    record FetchTask(long id, String entity, String entityId, String eventType, @Nullable Instant sourceTimestamp,
                     UUID correlationId, int attempts) {
    }

    /** Due {@code NEEDS_FETCH} rows with a free lease, oldest first ({@code FOR UPDATE SKIP LOCKED}, level 2). */
    List<FetchTask> claim(String worker, int limit, Duration lease);

    /** Closes a claimed gap row as {@code SKIPPED} with {@code note}; false when the lease was lost. */
    boolean close(long id, String worker, String note);

    /** Gives a claimed row back for a later try after a failed fetch. */
    void release(long id, String worker, Duration delay, String errorCode);
}
