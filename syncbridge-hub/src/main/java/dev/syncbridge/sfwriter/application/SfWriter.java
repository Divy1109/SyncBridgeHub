package dev.syncbridge.sfwriter.application;

import dev.syncbridge.platform.api.FlowControl;
import dev.syncbridge.platform.api.LoopHeartbeats;
import dev.syncbridge.platform.domain.FlowId;
import dev.syncbridge.platform.domain.SyncBridgeException;
import dev.syncbridge.sfwriter.port.SalesforceWriteGateway;
import dev.syncbridge.sfwriter.port.SalesforceWriteGateway.RecordResult;
import dev.syncbridge.sfwriter.port.SalesforceWriteGateway.RecordWrite;
import dev.syncbridge.sfwriter.port.SfWriteRepository.ClaimedWrite;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.List;
import dev.syncbridge.platform.domain.ErrorCode;
import dev.syncbridge.sfwriter.port.WriteLane;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * WF-08 loop (writer role, one instance): claim a batch of one sObject and lane, send it in one Composite call outside
 * any transaction, then TX-07. Flow {@code sf-write} paused → nothing is claimed. The governor tokens are taken by the
 * Salesforce client per call (ADR-0011; lanes and floors arrive in T-4.5).
 */
public class SfWriter {

    private static final Logger log = LoggerFactory.getLogger(SfWriter.class);
    private final SfWriteBatches batches;
    private final SalesforceWriteGateway salesforce;
    private final FlowControl flows;
    private final WriterSettings settings;
    private final String worker;
    private final MeterRegistry meters;
    private final LoopHeartbeats heartbeats;
    private volatile ScheduledFuture<?> loop;

    public SfWriter(SfWriteBatches batches, SalesforceWriteGateway salesforce, FlowControl flows,
                    WriterSettings settings, String worker, MeterRegistry meters,
                    LoopHeartbeats heartbeats) {
        this.heartbeats = heartbeats;
        this.batches = batches;
        this.salesforce = salesforce;
        this.flows = flows;
        this.settings = settings;
        this.worker = worker;
        this.meters = meters;
    }

    public synchronized void start(ScheduledExecutorService scheduler) {
        if (loop == null) {
            loop = scheduler.scheduleWithFixedDelay(heartbeats.beating("sf-writer", this::drain), 0,
                    settings.poll().toMillis(), TimeUnit.MILLISECONDS);
        }
    }

    public synchronized void stop() {
        if (loop != null) {
            loop.cancel(false);
            loop = null;
        }
    }

    public boolean isRunning() {
        return loop != null;
    }

    private void drain() {
        try {
            while (pollOnce() > 0) {
                heartbeats.beat("sf-writer"); // keep going while batches are due
            }
        } catch (RuntimeException e) {
            log.warn("Salesforce writer poll failed: {}", e.toString());
        }
    }

    /** Claims and sends one batch; returns the number of requests it carried. */
    public int pollOnce() {
        if (!flows.isRunning(FlowId.SF_WRITE)) {
            return 0;
        }
        Set<WriteLane> lanes = salesforce.openLanes();
        if (lanes.isEmpty()) {
            return 0;
        }
        UUID batchId = UUID.randomUUID();
        List<ClaimedWrite> batch = batches.claim(batchId, worker, lanes);
        if (batch.isEmpty()) {
            return 0;
        }
        String sobject = batch.getFirst().sobject();
        String lane = batch.getFirst().lane().name();
        meters.summary("syncbridge.sf.write.batch.size", "sobject", sobject).record(batch.size());
        SfWriteBatches.Counts counts;
        try {
            List<RecordWrite> records = batch.stream().map(w -> new RecordWrite(w.recordKey(), w.fields())).toList();
            String externalIdField = batch.getFirst().externalIdField();
            List<RecordResult> results = externalIdField == null
                    ? salesforce.update(sobject, records, batch.getFirst().lane())
                    : salesforce.upsert(sobject, externalIdField, records, batch.getFirst().lane());
            counts = batches.complete(batchId, batch, results);
        } catch (SyncBridgeException e) {
            if (e.code() == ErrorCode.GOVERNOR_NO_TOKEN || e.code() == ErrorCode.SF_LIMIT_EXCEEDED) {
                // nothing reached Salesforce, or the governor has just paused: no attempt is spent
                log.info("Composite call for {} {} deferred: {}", batch.size(), sobject, e.getMessage());
                int deferred = batches.deferBatch(batchId, batch, e.code().name());
                meters.counter("syncbridge.sf.write.requests", "lane", lane, "outcome", "DEFERRED").increment(deferred);
                return 0;
            }
            log.warn("Composite call for {} {} failed: {}", batch.size(), sobject, e.getMessage());
            counts = batches.failBatch(batchId, batch, e.code().name(), e.getMessage(), e.errorClass().retryable());
        }
        meters.counter("syncbridge.sf.write.requests", "lane", lane, "outcome", "SUCCEEDED").increment(counts.succeeded);
        meters.counter("syncbridge.sf.write.requests", "lane", lane, "outcome", "RETRY").increment(counts.retried);
        meters.counter("syncbridge.sf.write.requests", "lane", lane, "outcome", "FAILED").increment(counts.failed);
        meters.counter("syncbridge.sf.write.failed").increment(counts.failed); // ALR-11
        return batch.size();
    }
}
