package dev.syncbridge.platform.application;

import dev.syncbridge.platform.api.ClockPort;
import dev.syncbridge.platform.api.LeaseService;
import dev.syncbridge.platform.api.RetentionTarget;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.support.CronExpression;

/**
 * WF-17 retention purge (FR-42, docs/10 §8) in the {@code reconciler} role under lease {@code retention}. Each table is
 * purged in batches (one statement each, TX-13) until a batch comes back short, with a pause between batches; a run
 * stops at its time limit or when the lease is lost, and the next run carries on (purging is idempotent). A table
 * that fails is logged and the run moves on; two failed runs in a row log at error level (the alarm of WF-17).
 */
public class RetentionJob {

    public static final String LEASE = "retention";
    private static final Logger LOG = LoggerFactory.getLogger(RetentionJob.class);

    /** Batch size, pause between batches, run time limit and lease TTL. */
    public record Settings(int batchSize, Duration pause, Duration timeLimit, Duration leaseTtl) {
    }

    /** Rows deleted per table; {@code complete} is false when the time limit or a lost lease cut the run short. */
    public record Result(Map<String, Long> deleted, List<String> failedTables, boolean complete) {

        public long total() {
            return deleted.values().stream().mapToLong(Long::longValue).sum();
        }
    }

    private final List<RetentionTarget> targets;
    private final LeaseService leases;
    private final ClockPort clock;
    private final MeterRegistry meters;
    private final CronExpression schedule;
    private final Settings settings;
    private final Consumer<Duration> pause;
    private final AtomicInteger failedRunsInARow = new AtomicInteger();
    private volatile Instant lastSlot;

    public RetentionJob(List<RetentionTarget> targets, LeaseService leases, ClockPort clock, MeterRegistry meters,
                        CronExpression schedule, Settings settings, Consumer<Duration> pause) {
        this.targets = targets.stream().sorted(Comparator.comparing(t -> t.tables().getFirst())).toList();
        this.leases = leases;
        this.clock = clock;
        this.meters = meters;
        this.schedule = schedule;
        this.settings = settings;
        this.pause = pause;
        this.lastSlot = clock.now(); // the first slot after start-up is the first one taken
        meters.gauge("syncbridge.retention.failed.runs", failedRunsInARow);
    }

    /** One scheduler tick: keeps the lease, and runs when a scheduled time passed since the last run. */
    public Optional<Result> tick() {
        if (leases.tryAcquire(LEASE, settings.leaseTtl()).isEmpty()) {
            return Optional.empty();
        }
        Instant now = clock.now();
        ZonedDateTime next = schedule.next(lastSlot.atZone(ZoneOffset.UTC));
        if (next == null || next.toInstant().isAfter(now)) {
            return Optional.empty();
        }
        lastSlot = now;
        return Optional.of(runOnce());
    }

    /** Purges every table once, in order; the caller holds the lease. */
    public Result runOnce() {
        Instant deadline = clock.now().plus(settings.timeLimit());
        Map<String, Long> deleted = new LinkedHashMap<>();
        List<String> failed = new ArrayList<>();
        boolean complete = true;
        run:
        for (RetentionTarget target : targets) {
            for (String table : target.tables()) {
                long total = 0;
                try {
                    while (true) {
                        if (!clock.now().isBefore(deadline) || leases.tryAcquire(LEASE, settings.leaseTtl()).isEmpty()) {
                            complete = false;
                            break run;
                        }
                        int n = target.purgeBatch(table, settings.batchSize());
                        total += n;
                        if (n > 0) {
                            meters.counter("syncbridge.retention.deleted", "table", table).increment(n);
                        }
                        if (n < settings.batchSize()) {
                            break;
                        }
                        pause.accept(settings.pause());
                    }
                } catch (RuntimeException e) {
                    failed.add(table);
                    LOG.warn("retention purge of {} failed after {} rows", table, total, e);
                } finally {
                    deleted.put(table, total);
                }
            }
        }
        Result result = new Result(deleted, failed, complete);
        if (failed.isEmpty()) {
            failedRunsInARow.set(0);
            LOG.info("retention purge deleted {} rows{}: {}", result.total(), complete ? "" : " (stopped early)", deleted);
        } else if (failedRunsInARow.incrementAndGet() >= 2) {
            LOG.error("retention purge failed {} runs in a row; failed tables {}", failedRunsInARow.get(), failed);
        }
        return result;
    }
}
