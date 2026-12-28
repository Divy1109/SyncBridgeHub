package dev.syncbridge.ingest.application;

import dev.syncbridge.ingest.api.BackfillRequests;
import dev.syncbridge.ingest.domain.BackfillRun;
import dev.syncbridge.ingest.port.BackfillRunRepository;
import dev.syncbridge.platform.api.ApiProblemException;
import dev.syncbridge.platform.api.AuditActor;
import dev.syncbridge.platform.api.AuditEntry;
import dev.syncbridge.platform.api.AuditLog;
import dev.syncbridge.platform.api.ClockPort;
import dev.syncbridge.platform.api.IdGenerator;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** API-03 behind {@link BackfillRequests}: the backfill worker runs it on the BACKFILL lane (WF-07). */
@Service
public class BackfillRequestService implements BackfillRequests {

    private static final Duration MAX_WINDOW = Duration.ofDays(30);

    private final BackfillRuns runs;
    private final BackfillRunRepository repo;
    private final AuditLog audit;
    private final ClockPort clock;
    private final IdGenerator ids;

    public BackfillRequestService(BackfillRuns runs, BackfillRunRepository repo, AuditLog audit, ClockPort clock,
                                  IdGenerator ids) {
        this.runs = runs;
        this.repo = repo;
        this.audit = audit;
        this.clock = clock;
        this.ids = ids;
    }

    @Override
    @Transactional
    public UUID request(String entity, Instant windowStart, Instant windowEnd, String reason, AuditActor actor) {
        if (!SnapshotQueries.ENTITIES.contains(entity)) {
            throw new IllegalArgumentException("entity must be one of " + SnapshotQueries.ENTITIES);
        }
        if (!windowStart.isBefore(windowEnd) || windowEnd.isAfter(clock.now())) {
            throw new IllegalArgumentException("windowStart must be before windowEnd, and windowEnd not in the future");
        }
        if (Duration.between(windowStart, windowEnd).compareTo(MAX_WINDOW) > 0) {
            throw new IllegalArgumentException("the window must be at most 30 days");
        }
        repo.activeFor(entity).ifPresent(active -> {
            throw new ApiProblemException(409, "already-running", "Backfill run " + active.id() + " for " + entity
                    + " is " + active.status());
        });
        UUID corr = ids.newId();
        BackfillRun run = runs.open(BackfillRun.Trigger.OPERATOR, entity, windowStart, windowEnd,
                actor.name() == null ? actor.type() : actor.name(), reason, corr);
        audit.append(new AuditEntry(actor, "BACKFILL_REQUESTED", "backfill_run", run.id().toString(), reason, null,
                "{\"entity\":\"" + entity + "\",\"windowStart\":\"" + windowStart + "\",\"windowEnd\":\"" + windowEnd
                        + "\"}", "SUCCEEDED", null, corr));
        return run.id();
    }
}
