package dev.syncbridge.saga.application;

import dev.syncbridge.platform.api.FlowControl;
import dev.syncbridge.platform.api.LeaseService;
import dev.syncbridge.platform.domain.FlowId;
import dev.syncbridge.saga.domain.SagaStatus;
import dev.syncbridge.saga.port.SagaRepository;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * WF-14 under lease {@code saga-sweeper}: with {@code order-saga} running, send steps recorded {@code PENDING} while it
 * was paused (which re-arms their deadlines), then move overdue sagas to {@code NEEDS_ATTENTION}; one transaction per
 * saga ({@link SagaOperations}). A paused flow suspends deadlines. Gauge {@code syncbridge.saga.stuck} = sagas in
 * {@code NEEDS_ATTENTION} (ALR-08).
 */
public class SagaSweeper {

    public record Settings(int batch, Duration leaseTtl) {
    }

    /** What one sweep did. */
    public record Result(int dispatched, int markedOverdue, long stuck) {
    }

    private static final Logger log = LoggerFactory.getLogger(SagaSweeper.class);
    private final SagaRepository sagas;
    private final SagaOperations operations;
    private final FlowControl flows;
    private final LeaseService leases;
    private final Settings settings;
    private final AtomicLong stuck = new AtomicLong();

    public SagaSweeper(SagaRepository sagas, SagaOperations operations, FlowControl flows, LeaseService leases,
                       MeterRegistry meters, Settings settings) {
        this.sagas = sagas;
        this.operations = operations;
        this.flows = flows;
        this.leases = leases;
        this.settings = settings;
        meters.gauge("syncbridge.saga.stuck", stuck);
    }

    /** One scheduled tick: sweep only while holding the lease. */
    public void tick() {
        try {
            if (leases.tryAcquire("saga-sweeper", settings.leaseTtl()).isPresent()) {
                sweepOnce();
            }
        } catch (RuntimeException e) {
            log.warn("saga sweep failed: {}", e.toString());
        }
    }

    public Result sweepOnce() {
        int dispatched = 0;
        int overdue = 0;
        if (flows.isRunning(FlowId.ORDER_SAGA)) {
            for (UUID id : sagas.withPendingStep(settings.batch())) {
                dispatched += attempt(() -> operations.dispatchPending(id), id);
            }
            for (UUID id : sagas.overdue(settings.batch())) {
                overdue += attempt(() -> operations.markOverdue(id), id);
            }
        }
        stuck.set(sagas.countByStatus(SagaStatus.NEEDS_ATTENTION));
        return new Result(dispatched, overdue, stuck.get());
    }

    private static int attempt(java.util.function.BooleanSupplier action, UUID sagaId) {
        try {
            return action.getAsBoolean() ? 1 : 0;
        } catch (RuntimeException e) {
            // version conflict or lock timeout: the next sweep tries again
            log.info("saga {} skipped this sweep: {}", sagaId, e.toString());
            return 0;
        }
    }
}
