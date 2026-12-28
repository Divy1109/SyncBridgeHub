package dev.syncbridge.recon.application;

import dev.syncbridge.messaging.api.InboxActivity;
import dev.syncbridge.recon.domain.DiffType;
import dev.syncbridge.recon.domain.GroupComparison;
import dev.syncbridge.recon.domain.ReconDiff;
import dev.syncbridge.recon.port.ReconRepository;
import dev.syncbridge.sfwriter.api.SfWriteQueue;
import dev.syncbridge.sync.api.ReconSupport;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * FR-45 post-repair verification. A queued repair becomes {@code REPAIR_APPLIED} when its write succeeds (the writer's
 * outcome), when the saga of a missed order exists, or when its conflict case is closed and the record is quiet. An
 * applied repair is {@code REPAIRED} only if a fresh read of both sides gives equal field-group hashes; otherwise it is
 * {@code REPAIR_FAILED} with both hashes, never {@code REPAIRED}. A queued repair that sees no outcome within the
 * repair timeout fails.
 */
public class RepairVerifier {

    private static final Logger log = LoggerFactory.getLogger(RepairVerifier.class);

    private final ReconRepository repo;
    private final ReconRuns runs;
    private final RepairService repairs;
    private final ReconSupport sync;
    private final InboxActivity inbox;
    private final SfWriteQueue writes;
    private final ReconSettings settings;
    private final Supplier<SideReader> readers;
    private final MeterRegistry meters;

    RepairVerifier(ReconRepository repo, ReconRuns runs, RepairService repairs, ReconSupport sync,
                   InboxActivity inbox, SfWriteQueue writes, ReconSettings settings, Supplier<SideReader> readers,
                   MeterRegistry meters) {
        this.repo = repo;
        this.runs = runs;
        this.repairs = repairs;
        this.sync = sync;
        this.inbox = inbox;
        this.writes = writes;
        this.settings = settings;
        this.readers = readers;
        this.meters = meters;
    }

    /** One pass over queued and applied repairs; returns how many reached a final state. */
    public int pollOnce() {
        int done = 0;
        Instant timedOut = repo.databaseNow().minus(settings.repairTimeout());
        SideReader read = readers.get();
        for (ReconDiff d : repo.inStatus(ReconDiff.Status.REPAIR_QUEUED, settings.verifyBatch())) {
            if (applied(d)) {
                if (runs.move(d.id(), ReconDiff.Status.REPAIR_QUEUED, ReconDiff.Status.REPAIR_APPLIED, null, null,
                        null)) {
                    done += verify(d, read) ? 1 : 0;
                }
            } else if (d.actionedAt() != null && d.actionedAt().isBefore(timedOut)) {
                done += finish(d, ReconDiff.Status.REPAIR_QUEUED, ReconDiff.Status.REPAIR_FAILED,
                        "no repair outcome within " + settings.repairTimeout(), null);
            }
        }
        for (ReconDiff d : repo.inStatus(ReconDiff.Status.REPAIR_APPLIED, settings.verifyBatch())) {
            done += verify(d, read) ? 1 : 0;
        }
        return done;
    }

    private boolean applied(ReconDiff d) {
        String ref = d.repairRef() == null ? "" : d.repairRef();
        if (ref.startsWith("inbox:")) {
            return sync.orderSagaExists(Objects.requireNonNull(d.sfId(), "sfId"));
        }
        if (ref.startsWith("conflict:")) {
            String status = sync.caseStatus(UUID.fromString(ref.substring("conflict:".length()))).orElse("OPEN");
            return !status.equals("OPEN") && quiet(d);
        }
        return false; // a write: the writer's outcome moves it (ReconWriteOutcomes)
    }

    /** No pending write, unapplied event, open case, saga in progress or command in flight for the record. */
    private boolean quiet(ReconDiff d) {
        EntitySource src = EntitySources.of(d.entity());
        boolean busy = sync.bySfIdOrErpId(d.entity(), d.sfId(), d.erpId()).map(ReconSupport.RecordView::busy)
                .orElse(false);
        String writeKey = d.erpId() == null ? d.sfId() : src.writeKey(d.sfId(), d.erpId());
        return !busy && (writeKey == null || !writes.pending(src.sobject(), writeKey))
                && (d.sfId() == null || !inbox.pending(src.sfInboxEntity(), d.sfId()))
                && (d.erpId() == null || !inbox.pending(src.erpInboxEntity(), d.erpId()));
    }

    private boolean verify(ReconDiff d, SideReader read) {
        try {
            if (d.type() == DiffType.MISSING_SAGA || d.type() == DiffType.STUCK_PENDING) {
                boolean exists = sync.orderSagaExists(Objects.requireNonNull(d.sfId(), "sfId"));
                return finish(d, ReconDiff.Status.REPAIR_APPLIED, exists ? ReconDiff.Status.REPAIRED
                        : ReconDiff.Status.REPAIR_FAILED, exists ? null : "no saga after the repair",
                        Map.of("saga", exists ? "present" : "absent")) == 1;
            }
            GroupComparison c = repairs.reread(EntitySources.of(d.entity()),
                    Objects.requireNonNull(d.fieldGroup(), "fieldGroup"), d, read);
            Map<String, @Nullable Object> v = new LinkedHashMap<>();
            v.put("sfHash", c.sfHash());
            v.put("erpHash", c.erpHash());
            boolean match = c.sfHash() != null && c.sfHash().equals(c.erpHash());
            return finish(d, ReconDiff.Status.REPAIR_APPLIED, match ? ReconDiff.Status.REPAIRED
                    : ReconDiff.Status.REPAIR_FAILED, match ? null : "hashes differ after the repair", v) == 1;
        } catch (RuntimeException e) { // a read failed: the next pass verifies again
            log.warn("verification of diff {} failed: {}", d.id(), e.toString());
            return false;
        }
    }

    private int finish(ReconDiff d, ReconDiff.Status from, ReconDiff.Status to, @Nullable String reason,
                       @Nullable Map<String, @Nullable Object> verification) {
        if (!runs.move(d.id(), from, to, null, reason, verification)) {
            return 0;
        }
        meters.counter("syncbridge.recon.repairs", "result", to.name()).increment();
        return 1;
    }
}
