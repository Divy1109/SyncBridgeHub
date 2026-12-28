package dev.syncbridge.recon.application;

import dev.syncbridge.erp.api.ErpExports;
import dev.syncbridge.messaging.api.InboxActivity;
import dev.syncbridge.platform.api.ClockPort;
import dev.syncbridge.platform.api.FlowControl;
import dev.syncbridge.platform.api.IdGenerator;
import dev.syncbridge.recon.port.ReconRepository;
import dev.syncbridge.recon.port.SalesforceRecords;
import dev.syncbridge.sfwriter.api.SfWriteQueue;
import dev.syncbridge.sync.api.ReconSupport;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.function.Supplier;
import tools.jackson.databind.json.JsonMapper;

/**
 * Builds the WF-11 engine from its ports, so its internal parts stay package-private. The Salesforce and ERP clients
 * are resolved per run (a fresh {@link SideReader} counts one run's Salesforce calls).
 */
public final class ReconComponents {

    private final ReconciliationRunner runner;
    private final RepairService repairs;
    private final RepairVerifier verifier;

    /** {@code runs} must be the Spring bean (its methods are the WF-11 transactions). */
    public ReconComponents(ReconRepository repo, ReconRuns runs, Supplier<SalesforceRecords> salesforce,
                           Supplier<ErpExports> erp, ReconSupport sync, InboxActivity inbox, SfWriteQueue writes,
                           FlowControl flows, ClockPort clock, IdGenerator ids, ReconSettings settings,
                           JsonMapper json, MeterRegistry meters) {
        Supplier<SideReader> readers = () -> new SideReader(salesforce.get(), erp.get(), settings.pageAttempts(),
                sync.multiCurrency());
        ReconComparer comparer = new ReconComparer(runs, sync, inbox, writes, ids, settings);
        MissedOrders missed = new MissedOrders(json, settings.corporateCurrency());
        this.repairs = new RepairService(repo, runs, comparer, missed, sync, clock, ids, readers);
        this.verifier = new RepairVerifier(repo, runs, repairs, sync, inbox, writes, settings, readers, meters);
        this.runner = new ReconciliationRunner(repo, runs, comparer, repairs, flows, clock, ids, settings, readers,
                meters);
    }

    public ReconciliationRunner runner() {
        return runner;
    }

    public RepairService repairs() {
        return repairs;
    }

    public RepairVerifier verifier() {
        return verifier;
    }
}
