package dev.syncbridge.recon.application;

import dev.syncbridge.platform.api.ClockPort;
import dev.syncbridge.platform.api.FlowControl;
import dev.syncbridge.platform.api.IdGenerator;
import dev.syncbridge.platform.domain.ErrorCode;
import dev.syncbridge.platform.domain.FlowId;
import dev.syncbridge.platform.domain.SyncBridgeException;
import dev.syncbridge.recon.domain.ReconRun;
import dev.syncbridge.recon.port.ReconRepository;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * WF-11: one reconciliation run, start to end, on the calling thread. Extraction failures end the run {@code FAILED}
 * with the error code and no repairs (CMP-08); repairs run only when every entity was compared and the
 * {@code reconciliation-repair} flow is RUNNING.
 */
public class ReconciliationRunner {

    private static final Logger log = LoggerFactory.getLogger(ReconciliationRunner.class);

    /** Parameters of a run: an incremental run reads from the last completed run's start − overlap. */
    public record Request(ReconRun.Trigger trigger, List<String> scope, boolean full, String requestedBy,
                          @Nullable String reason) {
    }

    private final ReconRepository repo;
    private final ReconRuns runs;
    private final ReconComparer comparer;
    private final RepairService repairs;
    private final FlowControl flows;
    private final ClockPort clock;
    private final IdGenerator ids;
    private final ReconSettings settings;
    private final Supplier<SideReader> readers;
    private final MeterRegistry meters;

    ReconciliationRunner(ReconRepository repo, ReconRuns runs, ReconComparer comparer, RepairService repairs,
                         FlowControl flows, ClockPort clock, IdGenerator ids, ReconSettings settings,
                         Supplier<SideReader> readers, MeterRegistry meters) {
        this.repo = repo;
        this.runs = runs;
        this.comparer = comparer;
        this.repairs = repairs;
        this.flows = flows;
        this.clock = clock;
        this.ids = ids;
        this.settings = settings;
        this.readers = readers;
        this.meters = meters;
    }

    /** Opens and runs; empty when another run is RUNNING ({@code ux_recon_single_running}). */
    public Optional<ReconRun> run(Request r) {
        return open(r).flatMap(this::executeOpened);
    }

    /** Opens a RUNNING run in the caller's transaction (API-26); empty when another run is RUNNING. */
    public Optional<ReconRun> open(Request r) {
        List<String> scope = r.scope().isEmpty() ? EntitySources.ALL : r.scope();
        for (String e : scope) {
            EntitySources.of(e); // rejects an entity that is not reconciled
        }
        if (r.trigger() == ReconRun.Trigger.OPERATOR && (r.reason() == null || r.reason().strip().length() < 10)) {
            throw new SyncBridgeException(ErrorCode.VALIDATION_FAILED, "an operator run needs a reason (10+ chars)");
        }
        Instant since = r.full() ? null
                : repo.lastCompletedStart(false).map(t -> t.minus(settings.overlap())).orElse(null);
        ReconRun opened = new ReconRun(ids.newId(), r.trigger(), scope, since, ReconRun.Status.RUNNING,
                ReconRun.Counters.ZERO, r.requestedBy(), r.reason(), null, ids.newId(), null, null);
        return runs.open(opened);
    }

    /** Runs an opened run to its end, outside any transaction (it reads both systems). */
    public Optional<ReconRun> executeOpened(ReconRun run) {
        Timer.Sample sample = Timer.start(meters);
        execute(run);
        sample.stop(meters.timer("syncbridge.recon.duration.seconds"));
        return repo.findRun(run.id());
    }

    /** Whether a weekly full run is due (no completed full run within {@code fullEvery}). */
    public boolean fullDue() {
        return repo.lastCompletedStart(true).map(t -> t.isBefore(clock.now().minus(settings.fullEvery())))
                .orElse(true);
    }

    private void execute(ReconRun run) {
        SideReader read = readers.get();
        Instant now = clock.now();
        Instant deadline = now.plus(settings.timeLimit());
        ReconComparer.Settled settled = new ReconComparer.Settled(now.minus(settings.settle()),
                repo.databaseNow().minus(settings.settle()), now.minus(settings.stuckPending()));
        ReconRun.Counters counters = ReconRun.Counters.ZERO;
        List<ReconComparer.Candidate> candidates = new ArrayList<>();
        try {
            for (String entity : run.scope()) {
                ReconComparer.Outcome out = comparer.compare(run, EntitySources.of(entity), read, settled, () -> {
                    if (clock.now().isAfter(deadline)) {
                        throw new SyncBridgeException(ErrorCode.RECON_TIME_LIMIT, "run exceeded " + settings.timeLimit());
                    }
                });
                counters = counters.plus(out.counters());
                candidates.addAll(out.candidates());
            }
        } catch (SyncBridgeException e) {
            fail(run, counters, read, e.code(), e);
            return;
        } catch (RuntimeException e) {
            fail(run, counters, read, ErrorCode.INTERNAL, e);
            return;
        }
        int queued = 0;
        if (flows.isRunning(FlowId.RECONCILIATION_REPAIR)) {
            for (ReconComparer.Candidate c : candidates) {
                var diff = repo.openFor(c.entity(), c.recordKey(), c.type(), c.group());
                if (diff.isEmpty() || !diff.get().autoRepairable()) {
                    continue;
                }
                try {
                    if (repairs.auto(diff.get(), read, run.correlationId()) == RepairService.Result.QUEUED) {
                        queued++;
                    }
                } catch (RuntimeException e) { // one failed repair does not stop the others; the diff stays OPEN
                    log.warn("auto-repair of diff {} failed: {}", diff.get().id(), e.toString());
                }
            }
        }
        counters = counters.plus(new ReconRun.Counters(0, 0, queued, 0, read.salesforceCalls()));
        runs.finish(run.id(), ReconRun.Status.COMPLETED, counters, null);
        meters.counter("syncbridge.recon.diffs", "result", "found").increment(counters.diffs());
        log.info("reconciliation {} completed: {} compared, {} diffs, {} repairs queued, {} in flight", run.id(),
                counters.compared(), counters.diffs(), queued, counters.skippedInFlight());
    }

    private void fail(ReconRun run, ReconRun.Counters counters, SideReader read, ErrorCode code, Exception e) {
        log.error("reconciliation {} failed with {}: {}", run.id(), code, e.toString());
        runs.finish(run.id(), ReconRun.Status.FAILED,
                counters.plus(new ReconRun.Counters(0, 0, 0, 0, read.salesforceCalls())), code);
    }
}
