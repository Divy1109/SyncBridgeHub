package dev.syncbridge.recon.application;

import dev.syncbridge.platform.api.ClockPort;
import dev.syncbridge.platform.api.IdGenerator;
import dev.syncbridge.platform.domain.ErrorCode;
import dev.syncbridge.platform.domain.SyncBridgeException;
import dev.syncbridge.recon.domain.DiffType;
import dev.syncbridge.recon.domain.GroupComparison;
import dev.syncbridge.recon.domain.ReconDiff;
import dev.syncbridge.recon.domain.RepairAction;
import dev.syncbridge.recon.port.ReconRepository;
import dev.syncbridge.sfwriter.api.SfWriteRequest;
import dev.syncbridge.sfwriter.api.WriteOrigin;
import dev.syncbridge.sync.api.ReconSupport;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;

/**
 * Step 5 of WF-11 and the operator's API-30/31 (FR-30). Every repair first re-reads both sides (the immediate
 * re-check of FR-29): a drift that has gone is {@code AUTO_RESOLVED}, one that changed its nature is left for the next
 * run. Repairs use the normal paths: the writer on the REPAIR lane, the order event of a missed order, or a conflict
 * case for a two-way group (an operator only).
 */
public class RepairService {

    public enum Result { QUEUED, AUTO_RESOLVED, CHANGED }

    private final ReconRepository repo;
    private final ReconRuns runs;
    private final ReconComparer comparer;
    private final MissedOrders missed;
    private final ReconSupport sync;
    private final ClockPort clock;
    private final IdGenerator ids;
    private final Supplier<SideReader> readers;

    RepairService(ReconRepository repo, ReconRuns runs, ReconComparer comparer, MissedOrders missed,
                  ReconSupport sync, ClockPort clock, IdGenerator ids, Supplier<SideReader> readers) {
        this.repo = repo;
        this.runs = runs;
        this.comparer = comparer;
        this.missed = missed;
        this.sync = sync;
        this.clock = clock;
        this.ids = ids;
        this.readers = readers;
    }

    /**
     * An operator's repair (API-30). A {@code REPAIR_FAILED} diff goes back to OPEN and is tried again; throws
     * {@code INVALID_STATE} for any other status or a diff with no v1 repair.
     */
    public Result repair(UUID diffId, String actor, String reason) {
        requireReason(reason);
        ReconDiff d = repo.findDiff(diffId).orElseThrow(() -> new SyncBridgeException(ErrorCode.NOT_FOUND,
                "no reconciliation diff " + diffId));
        if (d.status() == ReconDiff.Status.REPAIR_FAILED
                && runs.move(diffId, ReconDiff.Status.REPAIR_FAILED, ReconDiff.Status.OPEN, actor, reason, null)) {
            d = repo.findDiff(diffId).orElseThrow();
        }
        return attempt(d, readers.get(), ids.newId(), actor, reason, true);
    }

    /** An operator's dismissal (API-31): OPEN → DISMISSED. */
    public void dismiss(UUID diffId, String actor, String reason) {
        requireReason(reason);
        if (!runs.move(diffId, ReconDiff.Status.OPEN, ReconDiff.Status.DISMISSED, actor, reason, null)) {
            throw new SyncBridgeException(ErrorCode.INVALID_STATE, "diff " + diffId + " is not OPEN");
        }
    }

    Result auto(ReconDiff d, SideReader read, UUID correlationId) {
        return attempt(d, read, correlationId, null, null, false);
    }

    private Result attempt(ReconDiff d, SideReader read, UUID corr, @Nullable String actor, @Nullable String reason,
                           boolean operator) {
        if (d.status() != ReconDiff.Status.OPEN) {
            throw new SyncBridgeException(ErrorCode.INVALID_STATE, "diff " + d.id() + " is " + d.status());
        }
        if (d.type() == DiffType.MISSING_SAGA || d.type() == DiffType.STUCK_PENDING) {
            String opp = Objects.requireNonNull(d.sfId(), "sfId");
            if (sync.orderSagaExists(opp)) {
                return resolved(d);
            }
            runs.queueSaga(d, missed.event(opp, d.id(), corr, clock.now(), read), actor, reason);
            return Result.QUEUED;
        }
        if (d.repairAction() == RepairAction.RELEASE_RESERVATION || d.repairAction() == RepairAction.SEND_TO_ERP) {
            throw new SyncBridgeException(ErrorCode.INVALID_STATE, d.repairAction()
                    + " repairs are not offered in v1; resolve the order or record in the ERP and dismiss the diff");
        }
        EntitySource src = EntitySources.of(d.entity());
        String group = Objects.requireNonNull(d.fieldGroup(), "fieldGroup");
        GroupComparison now = reread(src, group, d, read);
        Optional<GroupComparison.Planned> plan = now.plan();
        if (plan.isEmpty()) {
            return resolved(d);
        }
        if (plan.get().type() != d.type()) {
            return Result.CHANGED;
        }
        if (d.repairAction() == RepairAction.WRITE_TO_SALESFORCE) {
            SfWriteRequest write = src.repairWrite(group, now.sfId(), Objects.requireNonNull(d.erpId(), "erpId"),
                    Objects.requireNonNull(now.erp(), "erp values"),
                    new WriteOrigin(WriteOrigin.Kind.RECON, "recon:" + d.id(), true), corr,
                    new EntitySource.RepairSettings(sync.standardPricebookId(), sync.multiCurrency(), clock.now()));
            if (write == null) {
                throw new SyncBridgeException(ErrorCode.INVALID_STATE, "no Salesforce write for " + d.entity() + "/"
                        + group);
            }
            runs.queueWrite(d, write, actor, reason);
            return Result.QUEUED;
        }
        // a two-way group: only an operator repairs it, and only through a conflict case (FC-35)
        if (!operator || now.sf() == null || now.erp() == null || now.sourceOfTruth() != null) {
            throw new SyncBridgeException(ErrorCode.INVALID_STATE, "diff " + d.id() + " has no automatic repair");
        }
        runs.queueCase(d, now.sf(), now.erp(), corr, Objects.requireNonNull(actor), Objects.requireNonNull(reason));
        return Result.QUEUED;
    }

    /** Both sides of the diff's group as they are now. */
    GroupComparison reread(EntitySource src, String group, ReconDiff d, SideReader read) {
        String key = d.erpId();
        Map<String, @Nullable String> sfRow = null;
        Map<String, @Nullable String> erpItem = null;
        if (key != null) {
            sfRow = read.sfByKey(src, key).orElse(null);
            erpItem = read.erpByKey(src, key).orElse(null);
        } else if (d.sfId() != null) {
            sfRow = read.soql(src.select(read.multiCurrency()) + " AND Id = " + SideReader.id(d.sfId())).stream()
                    .findFirst().orElse(null);
            key = sfRow == null ? null : sfRow.get(src.keyField());
            erpItem = key == null ? null : read.erpByKey(src, key).orElse(null);
        }
        String sfId = sfRow != null ? sfRow.get("Id") : erpItem != null && src.sfIdOf(erpItem) != null
                ? src.sfIdOf(erpItem) : d.sfId();
        return comparer.comparison(src, group, sfId, key == null ? d.recordKey() : key, sfRow, erpItem);
    }

    private Result resolved(ReconDiff d) {
        runs.move(d.id(), ReconDiff.Status.OPEN, ReconDiff.Status.AUTO_RESOLVED, null, null, null);
        return Result.AUTO_RESOLVED;
    }

    private static void requireReason(String reason) {
        if (reason.strip().length() < 10 || reason.length() > 500) {
            throw new SyncBridgeException(ErrorCode.VALIDATION_FAILED, "reason must be 10 to 500 characters");
        }
    }
}
