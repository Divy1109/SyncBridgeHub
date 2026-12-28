package dev.syncbridge.ingest.application;

import dev.syncbridge.ingest.domain.BackfillRun;
import dev.syncbridge.ingest.port.BackfillRunRepository;
import dev.syncbridge.messaging.api.InboxFetchQueue;
import dev.syncbridge.messaging.api.InboxWriter;
import dev.syncbridge.messaging.api.NewInboxEvent;
import dev.syncbridge.platform.api.IdGenerator;
import dev.syncbridge.platform.domain.ErrorCode;
import dev.syncbridge.platform.domain.SyncBridgeException;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.annotation.Transactional;

/**
 * The transactions of WF-09: opening a run (one active run per entity, INV-07), claiming it, and per page the inbox
 * inserts with the run counters (TX "per page", docs/13 WF-09). Salesforce is never called inside these.
 */
public class BackfillRuns {

    private static final Logger log = LoggerFactory.getLogger(BackfillRuns.class);

    private final BackfillRunRepository runs;
    private final InboxWriter inbox;
    private final InboxFetchQueue fetches;
    private final IdGenerator ids;
    private final BackfillSettings settings;
    private final MeterRegistry meters;

    public BackfillRuns(BackfillRunRepository runs, InboxWriter inbox, InboxFetchQueue fetches, IdGenerator ids,
                        BackfillSettings settings, MeterRegistry meters) {
        this.runs = runs;
        this.inbox = inbox;
        this.fetches = fetches;
        this.ids = ids;
        this.settings = settings;
        this.meters = meters;
    }

    /**
     * Opens a PENDING run for {@code [from, to]}; when the entity already has an active run, that run is returned and
     * nothing is inserted (its records are re-read anyway; a later gap is found by reconciliation, FR-28).
     */
    @Transactional
    public BackfillRun open(BackfillRun.Trigger trigger, String entity, Instant from, Instant to, String requestedBy,
                            @Nullable String reason, UUID correlationId) {
        if (!SnapshotQueries.ENTITIES.contains(entity)) {
            throw new SyncBridgeException(ErrorCode.VALIDATION_FAILED, "no backfill for entity " + entity);
        }
        Instant start = from.isBefore(to) ? from : to.minusSeconds(1);
        BackfillRun run = new BackfillRun(ids.newId(), trigger, entity, start, to, null, null, null,
                BackfillRun.Status.PENDING, 0, 0, 0, requestedBy, reason, null, correlationId);
        Optional<BackfillRun> inserted = runs.insertPending(run);
        if (inserted.isPresent()) {
            log.warn("backfill run {} opened for {} over [{}, {}] ({})", run.id(), entity, start, to, trigger);
            meters.counter("syncbridge.backfill.runs", "entity", entity, "trigger", trigger.name()).increment();
            return inserted.get();
        }
        BackfillRun active = runs.activeFor(entity).orElseThrow(() -> new SyncBridgeException(ErrorCode.INTERNAL,
                "backfill run for " + entity + " neither inserted nor active"));
        log.info("backfill for {} requested ({}); run {} is already active", entity, trigger, active.id());
        return active;
    }

    @Transactional
    public Optional<BackfillRun> claim(String worker) {
        return runs.claim(worker, settings.lease());
    }

    @Transactional
    public boolean begin(BackfillRun run, String worker, BackfillRun.Method method, int found,
                         @Nullable String bulkJobId, int apiCalls) {
        return runs.begin(run.id(), worker, method, found, bulkJobId, apiCalls, settings.lease());
    }

    /** One page: the snapshot rows (duplicates ignored at the door) and the run counters together. */
    @Transactional
    public boolean storePage(BackfillRun run, String worker, List<NewInboxEvent> rows, @Nullable String next,
                             int apiCalls) {
        InboxWriter.Result r = inbox.store(rows);
        meters.counter("syncbridge.backfill.records", "entity", run.entity()).increment(r.inserted());
        return runs.progress(run.id(), worker, r.inserted(), apiCalls, next, settings.lease());
    }

    @Transactional
    public boolean finish(BackfillRun run, String worker, BackfillRun.Status status, @Nullable ErrorCode error,
                          int apiCalls) {
        return runs.finish(run.id(), worker, status, error == null ? null : error.name(), apiCalls);
    }

    /** A gap fetch's result: the snapshot row and the closed gap row commit together. */
    @Transactional
    public boolean replaceGap(long gapRowId, String worker, NewInboxEvent snapshot, String note) {
        inbox.store(List.of(snapshot));
        return fetches.close(gapRowId, worker, note);
    }

    /** {@code GAP_OVERFLOW}: a backfill for the entity and the closed gap row commit together. */
    @Transactional
    public boolean overflow(long gapRowId, String worker, String entity, Instant from, Instant to,
                            UUID correlationId) {
        BackfillRun run = open(BackfillRun.Trigger.GAP_EVENT, entity, from, to, "system", null, correlationId);
        return fetches.close(gapRowId, worker, "GAP_OVERFLOW: backfill run " + run.id());
    }
}
