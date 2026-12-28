package dev.syncbridge.ingest.application;

import dev.syncbridge.ingest.port.SalesforceQueries;
import dev.syncbridge.ingest.port.SalesforceQueries.Lane;
import dev.syncbridge.messaging.api.InboxFetchQueue;
import dev.syncbridge.messaging.api.InboxFetchQueue.FetchTask;
import dev.syncbridge.messaging.api.NewInboxEvent;
import dev.syncbridge.platform.api.ClockPort;
import dev.syncbridge.platform.api.FlowControl;
import dev.syncbridge.platform.domain.ErrorCode;
import dev.syncbridge.platform.domain.FlowId;
import dev.syncbridge.platform.domain.SyncBridgeException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Gap events (docs/12 §2.3): a {@code GAP_CREATE/UPDATE/DELETE/UNDELETE} row is resolved by reading the record by ID
 * on the LIVE lane, outside any transaction, and storing it as an {@code SF_BACKFILL} snapshot that replaces the gap
 * row in the record's order; a record no longer found is stored as a delete. {@code GAP_OVERFLOW} (no record IDs)
 * opens a backfill of the entity over {@code [commit − 5 min, now]}. A failed read gives the row back with a
 * growing delay; the row keeps blocking its key meanwhile, so nothing later overtakes the missed change.
 */
public class GapFetcher {

    private static final Logger log = LoggerFactory.getLogger(GapFetcher.class);
    private static final Duration MAX_DELAY = Duration.ofMinutes(10);

    private final InboxFetchQueue queue;
    private final BackfillRuns runs;
    private final SalesforceQueries salesforce;
    private final SnapshotQueries snapshots;
    private final FlowControl flows;
    private final ClockPort clock;
    private final BackfillSettings settings;
    private final String worker;

    public GapFetcher(InboxFetchQueue queue, BackfillRuns runs, SalesforceQueries salesforce,
                      SnapshotQueries snapshots, FlowControl flows, ClockPort clock, BackfillSettings settings,
                      String worker) {
        this.queue = queue;
        this.runs = runs;
        this.salesforce = salesforce;
        this.snapshots = snapshots;
        this.flows = flows;
        this.clock = clock;
        this.settings = settings;
        this.worker = worker;
    }

    /** Resolves up to one batch of gap rows; returns how many were claimed. */
    public int pollOnce() {
        if (!flows.isRunning(FlowId.BACKFILL)) {
            return 0;
        }
        List<FetchTask> tasks = queue.claim(worker, settings.fetchBatch(), settings.lease());
        for (FetchTask t : tasks) {
            try {
                resolve(t);
            } catch (SyncBridgeException e) {
                Duration delay = backoff(t.attempts());
                // the message names the HTTP status and Salesforce error code (e.g. "HTTP 400 INVALID_FIELD"), never a
                // body or token; without it an SF_VALIDATION retry cannot be diagnosed (20 Dec 2026)
                log.warn("gap fetch of {} {} failed ({}: {}); retry in {}", t.entity(), t.entityId(), e.code(),
                        e.getMessage(), delay);
                queue.release(t.id(), worker, delay, e.code().name());
            } catch (RuntimeException e) {
                log.error("gap fetch of {} {} failed unexpectedly", t.entity(), t.entityId(), e);
                queue.release(t.id(), worker, backoff(t.attempts()), ErrorCode.INTERNAL.name());
            }
        }
        return tasks.size();
    }

    private void resolve(FetchTask t) {
        if (!SnapshotQueries.ENTITIES.contains(t.entity())) {
            throw new SyncBridgeException(ErrorCode.VALIDATION_FAILED, "no gap fetch for entity " + t.entity());
        }
        if ("*".equals(t.entityId()) || "GAP_OVERFLOW".equals(t.eventType())) {
            Instant now = clock.now();
            Instant commit = t.sourceTimestamp() == null ? now : t.sourceTimestamp();
            runs.overflow(t.id(), worker, t.entity(), commit.minus(settings.lookBack()), now, t.correlationId());
            return;
        }
        // an operator's resync (API-07) reads on the REPAIR lane; a CDC gap on LIVE
        Lane lane = "RESYNC".equals(t.eventType()) ? Lane.REPAIR : Lane.LIVE;
        List<Map<String, @Nullable String>> rows = salesforce.query(SnapshotQueries.byId(t.entity(), t.entityId()),
                null, lane).rows();
        String prefix = "gap:" + t.id();
        NewInboxEvent snapshot = rows.isEmpty()
                ? snapshots.deleted(prefix, t.entity(), t.entityId(), t.sourceTimestamp(), t.correlationId())
                : snapshots.row(prefix, t.entity(), rows.getFirst(), t.correlationId());
        runs.replaceGap(t.id(), worker, snapshot, t.eventType() + ": fetched as SF_BACKFILL " + snapshot.eventType()
                + " " + snapshot.eventId());
    }

    private static Duration backoff(int attempts) {
        Duration d = Duration.ofSeconds(30L * Math.max(1, attempts));
        return d.compareTo(MAX_DELAY) > 0 ? MAX_DELAY : d;
    }
}
