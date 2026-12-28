package dev.syncbridge.recon.application;

import dev.syncbridge.platform.api.ClockPort;
import dev.syncbridge.platform.api.LeaseService;
import dev.syncbridge.recon.domain.ReconRun;
import dev.syncbridge.recon.port.ReconRepository;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.scheduling.support.CronExpression;

/**
 * WF-11 triggers in the reconciler role (lease {@code reconciler}): the schedule (daily 21:00 UTC), a weekly full run, and
 * a {@code POST_BACKFILL} run of the entities a completed backfill covered. The slot is missed only while no instance
 * holds the lease; the first slot after start-up is the first one taken, so a new installation does not reconcile
 * everything at boot.
 */
public class ReconScheduler {

    public static final String LEASE = "reconciler";

    private final ReconciliationRunner runner;
    private final ReconRepository repo;
    private final LeaseService leases;
    private final ClockPort clock;
    private final CronExpression schedule;
    private final Duration leaseTtl;
    private final Instant started;
    private final Set<String> afterBackfill = ConcurrentHashMap.newKeySet();

    public ReconScheduler(ReconciliationRunner runner, ReconRepository repo, LeaseService leases, ClockPort clock,
                          CronExpression schedule, Duration leaseTtl) {
        this.runner = runner;
        this.repo = repo;
        this.leases = leases;
        this.clock = clock;
        this.schedule = schedule;
        this.leaseTtl = leaseTtl;
        this.started = clock.now();
    }

    /** Asks for a POST_BACKFILL run of {@code entity} at the next tick. */
    public void afterBackfill(String entity) {
        if (EntitySources.ALL.contains(entity)) {
            afterBackfill.add(entity);
        }
    }

    /** One tick: runs what is due while this instance holds the lease; returns the run, if one ran. */
    public Optional<ReconRun> tick() {
        if (leases.tryAcquire(LEASE, leaseTtl).isEmpty()) {
            return Optional.empty();
        }
        if (!afterBackfill.isEmpty()) {
            List<String> scope = new ArrayList<>(afterBackfill);
            afterBackfill.removeAll(scope);
            return runner.run(new ReconciliationRunner.Request(ReconRun.Trigger.POST_BACKFILL, scope, false,
                    "system", "after a backfill run"));
        }
        Instant latestSlot = latestSlot(clock.now(), schedule);
        Optional<Instant> last = repo.recentRuns(1).stream().findFirst().map(ReconRun::startedAt);
        boolean due = last.isPresent() ? last.get().isBefore(latestSlot) : latestSlot.isAfter(started);
        if (!due) {
            return Optional.empty();
        }
        return runner.run(new ReconciliationRunner.Request(ReconRun.Trigger.SCHEDULED, EntitySources.ALL,
                runner.fullDue(), "system", null));
    }

    /** The most recent time of {@code schedule} (UTC) at or before {@code now}; a week back at most. */
    static Instant latestSlot(Instant now, CronExpression schedule) {
        ZonedDateTime t = now.atZone(ZoneOffset.UTC);
        ZonedDateTime latest = t.minusWeeks(1);
        for (ZonedDateTime next = schedule.next(latest); next != null && !next.isAfter(t); next = schedule.next(next)) {
            latest = next;
        }
        return latest.toInstant();
    }
}
