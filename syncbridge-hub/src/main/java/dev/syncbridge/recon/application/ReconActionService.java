package dev.syncbridge.recon.application;

import dev.syncbridge.platform.api.ApiProblemException;
import dev.syncbridge.platform.api.AuditActor;
import dev.syncbridge.platform.api.AuditEntry;
import dev.syncbridge.platform.api.AuditLog;
import dev.syncbridge.platform.api.DryRun;
import dev.syncbridge.recon.api.ReconActions;
import dev.syncbridge.recon.domain.DiffType;
import dev.syncbridge.recon.domain.ReconDiff;
import dev.syncbridge.recon.domain.ReconRun;
import dev.syncbridge.recon.domain.RepairAction;
import dev.syncbridge.recon.port.ReconRepository;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/** API-26, API-30 and API-31 behind {@link ReconActions}. */
public class ReconActionService implements ReconActions, AutoCloseable {

    private static final Logger log = LoggerFactory.getLogger(ReconActionService.class);

    private final ReconciliationRunner runner;
    private final RepairService repairs;
    private final ReconRepository repo;
    private final AuditLog audit;
    private final ExecutorService background;

    public ReconActionService(ReconciliationRunner runner, RepairService repairs, ReconRepository repo,
                              AuditLog audit, ExecutorService background) {
        this.runner = runner;
        this.repairs = repairs;
        this.repo = repo;
        this.audit = audit;
        this.background = background;
    }

    /** Stops a run in progress at shutdown; the stuck-run sweep closes its row. */
    @Override
    public void close() {
        background.shutdownNow();
    }

    @Override
    @Transactional
    public UUID requestRun(List<String> scope, String reason, AuditActor actor) {
        if (reason == null || reason.strip().length() < 10 || reason.length() > 500) {
            throw new IllegalArgumentException("reason must be 10 to 500 characters");
        }
        String who = actor.name() == null ? actor.type() : actor.name();
        ReconRun run;
        try {
            run = runner.open(new ReconciliationRunner.Request(ReconRun.Trigger.OPERATOR, scope, false, who, reason))
                    .orElseThrow(() -> new ApiProblemException(409, "already-running",
                            "A reconciliation run is already RUNNING"));
        } catch (dev.syncbridge.platform.domain.SyncBridgeException e) {
            throw new IllegalArgumentException(String.valueOf(e.getMessage()));
        }
        audit.append(new AuditEntry(actor, "RECONCILIATION_REQUESTED", "reconciliation_run", run.id().toString(),
                reason, null, "{\"scope\":\"" + String.join(",", run.scope()) + "\"}", "SUCCEEDED", null,
                run.correlationId()));
        Runnable go = () -> background.submit(() -> {
            try {
                runner.executeOpened(run);
            } catch (RuntimeException e) {
                log.error("operator reconciliation run {} failed", run.id(), e);
            }
        });
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    go.run();
                }
            });
        } else {
            go.run();
        }
        return run.id();
    }

    @Override
    public Repair repair(UUID diffId, String reason, AuditActor actor) {
        String who = actor.name() == null ? actor.type() : actor.name();
        ReconDiff before = repo.findDiff(diffId)
                .orElseThrow(() -> ApiProblemException.notFound("Reconciliation diff " + diffId));
        RepairService.Result result = repairs.repair(diffId, who, reason);
        ReconDiff after = repo.findDiff(diffId).orElseThrow();
        audit.append(new AuditEntry(actor, "DIFF_REPAIR_REQUESTED", "reconciliation_diff", diffId.toString(), reason,
                "{\"status\":\"" + before.status() + "\"}", "{\"status\":\"" + after.status() + "\",\"result\":\"" + result + "\"}",
                "SUCCEEDED", null, null));
        return new Repair(diffId, after.status().name(), result.name());
    }

    @Override
    @Transactional
    public void dismiss(UUID diffId, String reason, AuditActor actor) {
        if (repo.findDiff(diffId).isEmpty()) {
            throw ApiProblemException.notFound("Reconciliation diff " + diffId);
        }
        repairs.dismiss(diffId, actor.name() == null ? actor.type() : actor.name(), reason);
        audit.append(new AuditEntry(actor, "DIFF_DISMISSED", "reconciliation_diff", diffId.toString(), reason,
                "{\"status\":\"OPEN\"}", "{\"status\":\"DISMISSED\"}", "SUCCEEDED", null, null));
    }

    @Override
    @Transactional(readOnly = true)
    public DryRun previewRepair(UUID diffId) {
        ReconDiff d = repo.findDiff(diffId)
                .orElseThrow(() -> ApiProblemException.notFound("Reconciliation diff " + diffId));
        if (d.status() != ReconDiff.Status.OPEN && d.status() != ReconDiff.Status.REPAIR_FAILED) {
            return DryRun.blocked("invalid-state", "Diff " + diffId + " is " + d.status());
        }
        String record = d.entity() + " " + (d.sfId() == null ? d.erpId() : d.sfId());
        if (d.type() == DiffType.MISSING_SAGA || d.type() == DiffType.STUCK_PENDING) {
            return DryRun.allowed(List.of("re-read Opportunity " + d.sfId() + " from Salesforce",
                            "start its order saga from that read, unless one exists by then"), DryRun.Risk.NONE,
                    "One saga per Opportunity, ever (BR-01): a saga that exists by then is not started again.");
        }
        if (d.repairAction() == RepairAction.WRITE_TO_SALESFORCE) {
            return DryRun.allowed(List.of("re-read " + record + " in Salesforce and the ERP",
                            "if they still differ: write the ERP values of " + d.fieldGroup()
                                    + " to Salesforce on the REPAIR lane, then verify them (FR-45)"),
                    DryRun.Risk.NONE, "Nothing is written when the re-read shows the sides agree.");
        }
        if (d.repairAction() == RepairAction.NONE && d.fieldGroup() != null) {
            return DryRun.allowed(List.of("re-read " + record + " in Salesforce and the ERP",
                            "if they still differ: open a conflict case for " + d.fieldGroup()
                                    + " to resolve with API-23"), DryRun.Risk.NONE,
                    "A two-way group is never overwritten by a repair; the conflict case decides.");
        }
        return DryRun.blocked("invalid-state", d.repairAction() + " repairs are not offered in v1; resolve the "
                + "record in the ERP and dismiss the diff");
    }
}
