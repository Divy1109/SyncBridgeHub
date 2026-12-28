package dev.syncbridge.recon.application;

import dev.syncbridge.messaging.api.InboxWriter;
import dev.syncbridge.messaging.api.NewInboxEvent;
import dev.syncbridge.platform.domain.ErrorCode;
import dev.syncbridge.platform.domain.SyncBridgeException;
import dev.syncbridge.recon.domain.DiffType;
import dev.syncbridge.recon.domain.ReconDiff;
import dev.syncbridge.recon.domain.ReconRun;
import dev.syncbridge.recon.port.ReconRepository;
import dev.syncbridge.sfwriter.api.SfWriteQueue;
import dev.syncbridge.sfwriter.api.SfWriteRequest;
import dev.syncbridge.sync.api.ReconSupport;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.transaction.annotation.Transactional;

/**
 * The transactions of WF-11: TX-12 per page of diffs, and one per repair. A repair moves its diff (lock level 8)
 * before it queues the write (9), stores the order event (2, first) or opens the conflict case (4, 5, first).
 */
public class ReconRuns {

    /** A group whose two sides agree again: an OPEN diff of this drift is closed as AUTO_RESOLVED. */
    record Agreed(String entity, String recordKey, DiffType type, @Nullable String group) {
    }

    private final ReconRepository repo;
    private final SfWriteQueue writes;
    private final InboxWriter inbox;
    private final ReconSupport sync;

    public ReconRuns(ReconRepository repo, SfWriteQueue writes, InboxWriter inbox, ReconSupport sync) {
        this.repo = repo;
        this.writes = writes;
        this.inbox = inbox;
        this.sync = sync;
    }

    @Transactional
    public Optional<ReconRun> open(ReconRun run) {
        return repo.insertRun(run) ? repo.findRun(run.id()) : Optional.empty();
    }

    /** TX-12: one page of a run's findings. Returns how many of {@code diffs} were new (others were already open). */
    @Transactional
    public int storePage(List<ReconDiff> diffs, List<Agreed> agreed) {
        int inserted = 0;
        for (ReconDiff d : diffs) {
            if (repo.insertDiff(d)) {
                inserted++;
            }
        }
        for (Agreed a : agreed) {
            repo.autoResolve(a.entity(), a.recordKey(), a.type(), a.group());
        }
        return inserted;
    }

    @Transactional
    public boolean finish(UUID runId, ReconRun.Status status, ReconRun.Counters counters, @Nullable ErrorCode error) {
        return repo.finishRun(runId, status, counters, error == null ? null : error.name());
    }

    /** OPEN → REPAIR_QUEUED, then the write on the REPAIR lane; the writer's outcome moves the diff on. */
    @Transactional
    public long queueWrite(ReconDiff diff, SfWriteRequest write, @Nullable String actor, @Nullable String reason) {
        long[] id = new long[1];
        requireMoved(diff, () -> {
            id[0] = writes.enqueue(write);
            return "sf_write:" + id[0];
        }, actor, reason);
        return id[0];
    }

    /** The order event that stands in for the missed platform event (FR-34), then OPEN → REPAIR_QUEUED. */
    @Transactional
    public void queueSaga(ReconDiff diff, NewInboxEvent event, @Nullable String actor, @Nullable String reason) {
        inbox.store(List.of(event)); // level 2 before the diff (8)
        if (!repo.changeStatus(diff.id(), ReconDiff.Status.OPEN, ReconDiff.Status.REPAIR_QUEUED,
                "inbox:" + event.eventId(), actor, reason, null)) {
            throw moved(diff);
        }
    }

    /** An operator's repair of a two-way group: a field conflict case with both values (FC-35), then QUEUED. */
    @Transactional
    public UUID queueCase(ReconDiff diff, Map<String, @Nullable String> sfValues, Map<String, @Nullable String> erpValues,
                          UUID correlationId, String actor, String reason) {
        UUID caseId = sync.openDriftCase(diff.entity(), diff.sfId(), diff.erpId(),
                java.util.Objects.requireNonNull(diff.fieldGroup(), "fieldGroup"), sfValues, erpValues, correlationId);
        if (!repo.changeStatus(diff.id(), ReconDiff.Status.OPEN, ReconDiff.Status.REPAIR_QUEUED, "conflict:" + caseId,
                actor, reason, null)) {
            throw moved(diff);
        }
        return caseId;
    }

    @Transactional
    public boolean move(UUID diffId, ReconDiff.Status from, ReconDiff.Status to, @Nullable String actor,
                        @Nullable String reason, @Nullable Map<String, @Nullable Object> verification) {
        return repo.changeStatus(diffId, from, to, null, actor, reason, verification);
    }

    private void requireMoved(ReconDiff diff, java.util.function.Supplier<String> after, @Nullable String actor,
                              @Nullable String reason) {
        // the diff first (level 8), then the write (9); the reference is known only after the write is queued
        if (!repo.changeStatus(diff.id(), ReconDiff.Status.OPEN, ReconDiff.Status.REPAIR_QUEUED, "pending", actor,
                reason, null)) {
            throw moved(diff);
        }
        String ref = after.get();
        repo.changeStatus(diff.id(), ReconDiff.Status.REPAIR_QUEUED, ReconDiff.Status.REPAIR_QUEUED, ref, null, null,
                null);
    }

    private static SyncBridgeException moved(ReconDiff diff) {
        return new SyncBridgeException(ErrorCode.INVALID_STATE, "diff " + diff.id() + " is no longer OPEN");
    }
}
