package dev.syncbridge.sync.application;

import dev.syncbridge.messaging.api.InboxClaim;
import dev.syncbridge.messaging.api.InboxClaimer;
import dev.syncbridge.messaging.api.InboxStatus;
import dev.syncbridge.messaging.api.LeaseLostException;
import dev.syncbridge.platform.api.FlowControl;
import dev.syncbridge.platform.api.InstanceId;
import dev.syncbridge.platform.api.LoopHeartbeats;
import dev.syncbridge.platform.domain.ErrorClass;
import dev.syncbridge.platform.domain.ErrorCode;
import dev.syncbridge.platform.domain.FlowId;
import dev.syncbridge.platform.domain.SyncBridgeException;
import dev.syncbridge.sync.domain.InboundEvent;
import dev.syncbridge.sync.domain.RejectedOrderException;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.ConcurrencyFailureException;
import org.springframework.dao.TransientDataAccessException;

/**
 * WF-02 (ADR-0007 phase 2). Each worker claims up to {@code claimBatch} heads of distinct keys (TX-02), transforms and
 * validates each outside any transaction, then applies it in TX-03. Failures are classified (docs/13 §3): optimistic
 * conflicts are retried locally three times; everything else goes to {@link InboxClaimer#fail}, which records ENT-13
 * and schedules a retry or quarantines the row (blocking only its own key).
 */
public class InboxProcessor {

    private static final Logger log = LoggerFactory.getLogger(InboxProcessor.class);
    static final int LOCAL_CONFLICT_RETRIES = 3;
    private final InboxClaimer claimer;
    private final ValidationChain chain;
    private final InboxApplyService apply;
    private final FlowControl flows;
    private final InstanceId instance;
    private final InboxProcessorSettings settings;
    private final ScheduledExecutorService scheduler;
    private final LoopHeartbeats heartbeats;
    private final MeterRegistry meters;
    private final Set<InboxStatus> claimable;
    private final List<ScheduledFuture<?>> workers = new ArrayList<>();

    public InboxProcessor(InboxClaimer claimer, ValidationChain chain, InboxApplyService apply, FlowControl flows,
                          InstanceId instance, InboxProcessorSettings settings, ScheduledExecutorService scheduler,
                          MeterRegistry meters, LoopHeartbeats heartbeats) {
        this.claimer = claimer;
        this.heartbeats = heartbeats;
        this.chain = chain;
        this.apply = apply;
        this.flows = flows;
        this.instance = instance;
        this.settings = settings;
        this.scheduler = scheduler;
        this.meters = meters;
        // gap events wait as NEEDS_FETCH, blocking their key, until the ingest gap fetcher replaces them with an
        // SF_BACKFILL snapshot (WF-09); the processor itself never fetches
        this.claimable = settings.fetchAvailable() ? EnumSet.of(InboxStatus.RECEIVED, InboxStatus.NEEDS_FETCH)
                : EnumSet.of(InboxStatus.RECEIVED);
    }

    public synchronized void start() {
        if (!workers.isEmpty()) {
            return;
        }
        for (int i = 0; i < settings.workers(); i++) {
            String workerId = instance.value() + "#" + i;
            String loop = "inbox#" + i;
            workers.add(scheduler.scheduleWithFixedDelay(heartbeats.beating(loop, () -> drain(workerId, loop)), 0,
                    settings.idlePoll().toMillis(), TimeUnit.MILLISECONDS));
        }
        log.info("inbox processor started with {} workers", settings.workers());
    }

    public synchronized void stop() {
        workers.forEach(w -> w.cancel(false));
        workers.clear();
    }

    /** Claims and processes until no head is due; a paused flow claims nothing (in-flight rows finish). */
    void drain(String workerId, String loop) {
        try {
            while (pollOnce(workerId) > 0) {
                heartbeats.beat(loop);
                if (Thread.currentThread().isInterrupted()) {
                    return;
                }
            }
        } catch (RuntimeException e) {
            log.warn("inbox worker {} poll failed: {}", workerId, e.toString());
        }
    }

    public int pollOnce(String workerId) {
        if (!flows.isRunning(FlowId.INBOX_PROCESSING)) {
            return 0;
        }
        List<InboxClaim> claims = claimer.claimHeads(claimable, settings.claimBatch(), settings.lease(), workerId);
        claims.forEach(this::process);
        return claims.size();
    }

    /** Processes one claim; empty when the lease was lost and another worker owns the row (FC-25). */
    public Optional<InboxStatus> process(InboxClaim claim) {
        Object canonical;
        try {
            canonical = chain.transform(toInbound(claim));
        } catch (RejectedOrderException e) {
            canonical = e.rejection(); // applied like any change: its saga reports the failure (BR-02)
        } catch (SyncBridgeException e) {
            return fail(claim, e.code(), e.getMessage(), e);
        } catch (RuntimeException e) {
            log.error("transform of inbox event {} failed unexpectedly", claim.id(), e);
            return fail(claim, ErrorCode.INTERNAL, e.toString(), e);
        }
        for (int attempt = 1; ; attempt++) {
            try {
                Outcome outcome = apply.apply(claim, canonical);
                count(claim, outcome.status().name());
                return Optional.of(outcome.status());
            } catch (LeaseLostException e) {
                count(claim, "lease_lost");
                log.info("{}", e.getMessage());
                return Optional.empty();
            } catch (SyncBridgeException e) {
                if (e.errorClass() == ErrorClass.CONFLICT && attempt < LOCAL_CONFLICT_RETRIES) {
                    continue;
                }
                return fail(claim, e.code(), e.getMessage(), e);
            } catch (CannotAcquireLockException e) {
                return fail(claim, ErrorCode.DB_LOCK_TIMEOUT, e.getMostSpecificCause().getMessage(), e);
            } catch (ConcurrencyFailureException e) {
                return fail(claim, ErrorCode.DB_SERIALIZATION, e.getMostSpecificCause().getMessage(), e);
            } catch (TransientDataAccessException e) {
                return fail(claim, ErrorCode.DB_UNAVAILABLE, e.getMostSpecificCause().getMessage(), e);
            } catch (RuntimeException e) {
                log.error("apply of inbox event {} failed unexpectedly", claim.id(), e);
                return fail(claim, ErrorCode.INTERNAL, e.toString(), e);
            }
        }
    }

    private Optional<InboxStatus> fail(InboxClaim claim, ErrorCode code, String message, Throwable cause) {
        try {
            InboxStatus status = claimer.fail(claim, code, message, cause.getClass().getName());
            count(claim, status == InboxStatus.QUARANTINED ? "quarantined" : "retry");
            if (status == InboxStatus.QUARANTINED) {
                log.warn("inbox event {} ({}) quarantined: {} {}", claim.id(), claim.key(), code, message);
            }
            return Optional.of(status);
        } catch (LeaseLostException e) {
            count(claim, "lease_lost");
            return Optional.empty();
        }
    }

    private void count(InboxClaim claim, String outcome) {
        meters.counter("syncbridge.inbox.processed", "source", claim.source().name(),
                "outcome", outcome.toLowerCase(java.util.Locale.ROOT)).increment();
    }

    private static InboundEvent toInbound(InboxClaim c) {
        return new InboundEvent(c.source().name(), c.entity(), c.entityId(), c.eventType(), c.payloadJson(),
                c.correlationId(), c.sourceTimestamp(), c.commitUser(), c.changeOrigin(), c.changedFields());
    }
}
