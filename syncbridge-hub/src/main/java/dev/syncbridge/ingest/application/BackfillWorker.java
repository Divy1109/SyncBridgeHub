package dev.syncbridge.ingest.application;

import dev.syncbridge.ingest.domain.BackfillRun;
import dev.syncbridge.ingest.port.SalesforceQueries;
import dev.syncbridge.ingest.port.SalesforceQueries.BulkState;
import dev.syncbridge.ingest.port.SalesforceQueries.Lane;
import dev.syncbridge.messaging.api.NewInboxEvent;
import dev.syncbridge.platform.api.ClockPort;
import dev.syncbridge.platform.api.FlowControl;
import dev.syncbridge.platform.domain.ErrorCode;
import dev.syncbridge.platform.domain.FlowId;
import dev.syncbridge.platform.domain.SyncBridgeException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * WF-09 steps 3–6: takes a run, counts the window ({@code SELECT COUNT()}), reads it by REST query or, above the
 * threshold, a Bulk API 2.0 job, and stores each page as {@code SF_BACKFILL} snapshot rows under the BACKFILL lane.
 * A page is tried {@link BackfillSettings#pageAttempts()} times, then the run is {@code FAILED} with the error code.
 * A run whose worker died is taken again when its lease runs out; Bulk resumes from the stored locator, REST from the
 * start (its cursors expire), and the event IDs make the repeat insert nothing.
 */
public class BackfillWorker {

    private static final Logger log = LoggerFactory.getLogger(BackfillWorker.class);

    private final BackfillRuns runs;
    private final SalesforceQueries salesforce;
    private final SnapshotQueries snapshots;
    private final FlowControl flows;
    private final ClockPort clock;
    private final BackfillSettings settings;
    private final String worker;
    private final Consumer<Duration> pause;

    private final Consumer<dev.syncbridge.platform.api.BackfillCompleted> completed;

    public BackfillWorker(BackfillRuns runs, SalesforceQueries salesforce, SnapshotQueries snapshots,
                          FlowControl flows, ClockPort clock, BackfillSettings settings, String worker,
                          Consumer<Duration> pause) {
        this(runs, salesforce, snapshots, flows, clock, settings, worker, pause, e -> {
        });
    }

    public BackfillWorker(BackfillRuns runs, SalesforceQueries salesforce, SnapshotQueries snapshots,
                          FlowControl flows, ClockPort clock, BackfillSettings settings, String worker,
                          Consumer<Duration> pause, Consumer<dev.syncbridge.platform.api.BackfillCompleted> completed) {
        this.completed = completed;
        this.runs = runs;
        this.salesforce = salesforce;
        this.snapshots = snapshots;
        this.flows = flows;
        this.clock = clock;
        this.settings = settings;
        this.worker = worker;
        this.pause = pause;
    }

    /** Runs one claimable run to its end; false when there was none or the flow is paused. */
    public boolean runOnce() {
        if (!flows.isRunning(FlowId.BACKFILL)) {
            return false;
        }
        BackfillRun run = runs.claim(worker).orElse(null);
        if (run == null) {
            return false;
        }
        int[] calls = {run.apiCallsUsed()};
        try {
            execute(run, calls);
        } catch (SyncBridgeException e) {
            log.error("backfill run {} for {} failed: {} {}", run.id(), run.entity(), e.code(), e.getMessage());
            runs.finish(run, worker, BackfillRun.Status.FAILED, e.code(), calls[0]);
        } catch (RuntimeException e) {
            log.error("backfill run {} for {} failed unexpectedly", run.id(), run.entity(), e);
            runs.finish(run, worker, BackfillRun.Status.FAILED, ErrorCode.INTERNAL, calls[0]);
        }
        return true;
    }

    private void execute(BackfillRun run, int[] calls) {
        BackfillRun.Method method = run.method();
        String job = run.bulkJobId();
        String cursor = method == BackfillRun.Method.BULK_API_2 ? run.nextCursor() : null;
        String soql = SnapshotQueries.window(run.entity(), run.windowStart(), run.windowEnd());
        if (method == null) {
            long found = attempt(() -> salesforce.count(
                    SnapshotQueries.count(run.entity(), run.windowStart(), run.windowEnd()), Lane.BACKFILL), calls);
            method = found > settings.bulkThreshold() ? BackfillRun.Method.BULK_API_2 : BackfillRun.Method.REST_QUERY;
            job = method == BackfillRun.Method.BULK_API_2 ? attempt(() -> salesforce.startBulk(soql), calls) : null;
            if (!runs.begin(run, worker, method, (int) Math.min(found, Integer.MAX_VALUE), job, calls[0])) {
                return; // lease lost: another worker has the run now
            }
        }
        if (method == BackfillRun.Method.BULK_API_2) {
            awaitBulk(java.util.Objects.requireNonNull(job), calls);
        }
        do {
            String from = cursor;
            String jobId = job;
            SalesforceQueries.Page page = attempt(() -> jobId != null
                    ? salesforce.bulkResults(jobId, from, settings.pageSize())
                    : salesforce.query(soql, from, Lane.BACKFILL), calls);
            List<NewInboxEvent> rows = page.rows().stream()
                    .map(r -> snapshots.row("bf:" + run.id(), run.entity(), r, run.correlationId())).toList();
            if (!runs.storePage(run, worker, rows, page.next(), calls[0])) {
                return;
            }
            cursor = page.next();
        } while (cursor != null);
        if (runs.finish(run, worker, BackfillRun.Status.COMPLETED, null, calls[0])) {
            completed.accept(new dev.syncbridge.platform.api.BackfillCompleted(run.id(), run.entity()));
        }
        log.info("backfill run {} for {} completed", run.id(), run.entity());
    }

    private void awaitBulk(String job, int[] calls) {
        Instant deadline = clock.now().plus(settings.bulkMaxWait());
        while (true) {
            BulkState s = attempt(() -> salesforce.bulkState(job), calls);
            if (s == BulkState.COMPLETE) {
                return;
            }
            if (s == BulkState.FAILED) {
                throw new SyncBridgeException(ErrorCode.SF_VALIDATION, "Bulk API 2.0 job " + job + " failed");
            }
            if (!clock.now().isBefore(deadline)) {
                throw new SyncBridgeException(ErrorCode.SF_TIMEOUT, "Bulk API 2.0 job " + job + " not complete after "
                        + settings.bulkMaxWait());
            }
            pause.accept(settings.bulkPoll());
        }
    }

    /** One Salesforce call, tried up to {@code pageAttempts} times on retryable errors; each try counts. */
    private <T> T attempt(Supplier<T> call, int[] calls) {
        SyncBridgeException last = null;
        for (int i = 0; i < settings.pageAttempts(); i++) {
            calls[0]++;
            try {
                return call.get();
            } catch (SyncBridgeException e) {
                if (e.code().errorClass() != dev.syncbridge.platform.domain.ErrorClass.RETRYABLE) {
                    throw e;
                }
                last = e;
            }
        }
        throw java.util.Objects.requireNonNull(last);
    }
}
