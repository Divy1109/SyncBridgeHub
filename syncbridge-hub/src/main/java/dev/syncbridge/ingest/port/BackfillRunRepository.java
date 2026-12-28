package dev.syncbridge.ingest.port;

import dev.syncbridge.ingest.domain.BackfillRun;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** ENT-04 access. Leases use database time (docs/13 §2). */
public interface BackfillRunRepository {

    /** Inserts a PENDING run; empty when the entity already has an active run ({@code ux_backfill_active}). */
    Optional<BackfillRun> insertPending(BackfillRun run);

    Optional<BackfillRun> activeFor(String entity);

    Optional<BackfillRun> find(UUID id);

    List<BackfillRun> recent(int limit);

    /**
     * Takes the oldest PENDING run, or a RUNNING one whose lease ran out (its worker died), for {@code worker}:
     * status RUNNING, lease until now + {@code lease} ({@code FOR UPDATE SKIP LOCKED}).
     */
    Optional<BackfillRun> claim(String worker, Duration lease);

    /** Records the method chosen and the count; false when the lease was lost. */
    boolean begin(UUID id, String worker, BackfillRun.Method method, int found, @Nullable String bulkJobId,
                  int apiCalls, Duration lease);

    /** After a page: counters, the next cursor and a fresh lease; false when the lease was lost. */
    boolean progress(UUID id, String worker, int enqueued, int apiCalls, @Nullable String nextCursor, Duration lease);

    boolean finish(UUID id, String worker, BackfillRun.Status status, @Nullable String errorCode, int apiCalls);
}
