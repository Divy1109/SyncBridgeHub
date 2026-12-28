package dev.syncbridge.saga.application;

import dev.syncbridge.platform.api.ApiProblemException;
import dev.syncbridge.platform.api.AuditActor;
import dev.syncbridge.platform.api.AuditEntry;
import dev.syncbridge.platform.api.AuditLog;
import dev.syncbridge.platform.api.DryRun;
import dev.syncbridge.platform.api.FlowControl;
import dev.syncbridge.platform.domain.FlowId;
import dev.syncbridge.saga.domain.OrderSaga;
import dev.syncbridge.saga.domain.SagaInstance;
import dev.syncbridge.saga.domain.SagaStatus;
import dev.syncbridge.saga.domain.SagaStep;
import dev.syncbridge.saga.domain.StepRecord;
import dev.syncbridge.saga.domain.StepStatus;
import dev.syncbridge.saga.port.SagaRepository;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Saga maintenance in one transaction per saga (lock order: saga 6 → step 7 → write request 9 → outbox 10 → audit 12):
 * the WF-14 sweep actions ({@link #dispatchPending}, {@link #markOverdue}) and the operator hooks behind API-13
 * ({@link #retry}) and API-14 ({@link #forceCompensation}). The HTTP endpoints come with the ops API (S6).
 */
@Service
public class SagaOperations implements dev.syncbridge.saga.api.SagaActions {

    private static final Logger log = LoggerFactory.getLogger(SagaOperations.class);
    private final SagaRepository sagas;
    private final SagaStepDispatcher dispatcher;
    private final AuditLog audit;
    private final FlowControl flows;
    private final SagaSettings settings;
    private final MeterRegistry meters;

    public SagaOperations(SagaRepository sagas, SagaStepDispatcher dispatcher, AuditLog audit, FlowControl flows,
                          SagaSettings settings, MeterRegistry meters) {
        this.sagas = sagas;
        this.dispatcher = dispatcher;
        this.audit = audit;
        this.flows = flows;
        this.settings = settings;
        this.meters = meters;
    }

    /** Sends the current step recorded {@code PENDING} while {@code order-saga} was paused; re-arms the deadline. */
    @Transactional
    public boolean dispatchPending(UUID sagaId) {
        if (!flows.isRunning(FlowId.ORDER_SAGA)) {
            return false;
        }
        Optional<SagaInstance> found = sagas.lock(sagaId);
        if (found.isEmpty() || found.get().status().isTerminal() || found.get().currentStep() == null) {
            return false;
        }
        SagaInstance saga = found.get();
        Optional<StepRecord> step = sagas.latestStep(saga.id(), saga.currentStep());
        if (step.isEmpty() || step.get().status() != StepStatus.PENDING) {
            return false;
        }
        StepRecord pending = sagas.lockStep(step.get().id()).orElseThrow();
        SagaInstance next = saga.status() == SagaStatus.STARTED ? OrderSaga.retry(saga).saga() : saga;
        sagas.update(next, settings.stepDeadline());
        dispatcher.dispatchPending(next, pending);
        return true;
    }

    /** WF-14 steps 2–3: an overdue saga becomes {@code NEEDS_ATTENTION} and Salesforce is told. */
    @Transactional
    public boolean markOverdue(UUID sagaId) {
        Optional<SagaInstance> found = sagas.lock(sagaId);
        if (found.isEmpty() || !sagas.isOverdue(sagaId)) {
            return false;
        }
        SagaInstance saga = found.get();
        if (saga.status() != SagaStatus.RUNNING && saga.status() != SagaStatus.COMPENSATING) {
            return false;
        }
        SagaInstance next = OrderSaga.overdue(saga);
        sagas.update(next, settings.stepDeadline());
        dispatcher.reportAttention(next);
        meters.counter("syncbridge.saga.completed", "outcome", SagaStatus.NEEDS_ATTENTION.name()).increment();
        log.warn("saga {} for {} needs attention: {}", saga.id(), saga.businessKey(), next.attentionReason());
        return true;
    }

    /**
     * API-13: a new attempt of the current step with the same command ID (the ERP dedups), deadline reset, status back
     * to {@code RUNNING} or {@code COMPENSATING}; audit {@code SAGA_STEP_RETRIED}.
     */
    @Transactional
    public SagaInstance retry(UUID sagaId, String reason, long expectedVersion, AuditActor actor,
                              @Nullable UUID requestId) {
        SagaInstance saga = lockChecked(sagaId, expectedVersion);
        boolean stuck = saga.status() == SagaStatus.NEEDS_ATTENTION
                || ((saga.status() == SagaStatus.RUNNING || saga.status() == SagaStatus.COMPENSATING)
                && sagas.isOverdue(sagaId));
        if (!stuck || saga.currentStep() == null) {
            throw ApiProblemException.invalidState("Saga is " + saga.status()
                    + "; retry needs NEEDS_ATTENTION or a passed step deadline");
        }
        SagaStep step = saga.currentStep();
        UUID commandId = sagas.latestStep(saga.id(), step).map(StepRecord::commandId).orElse(null);
        OrderSaga.Decision d = OrderSaga.retry(saga);
        sagas.update(d.saga(), settings.stepDeadline());
        dispatcher.redispatch(d.saga(), step, commandId);
        audit(actor, "SAGA_STEP_RETRIED", saga, d.saga(), reason, requestId);
        return d.saga();
    }

    /**
     * API-14: compensations for completed steps in reverse (C3, C2, C0), before the pivot only; the current step's
     * open attempt is closed so a late outcome of it is ignored. Audit {@code SAGA_COMPENSATION_FORCED}.
     */
    @Transactional
    public SagaInstance forceCompensation(UUID sagaId, String reason, long expectedVersion, AuditActor actor,
                                          @Nullable UUID requestId) {
        SagaInstance saga = lockChecked(sagaId, expectedVersion);
        OrderSaga.Decision d;
        try {
            d = OrderSaga.forceCompensation(saga, reason);
        } catch (IllegalStateException e) {
            throw ApiProblemException.invalidState(String.valueOf(e.getMessage()));
        }
        if (saga.currentStep() != null) {
            Optional<StepRecord> open = sagas.latestStep(saga.id(), saga.currentStep());
            if (open.isPresent() && !open.get().status().isFinal()) {
                sagas.lockStep(open.get().id());
                sagas.stepFinished(open.get().id(), StepStatus.FAILED_PERMANENT, null, "COMPENSATION_FORCED",
                        "closed by an operator's force compensation");
            }
        }
        sagas.update(d.saga(), settings.stepDeadline());
        if (d.dispatch() != null) {
            dispatcher.dispatch(d.saga(), d.dispatch(), null, flows.isRunning(FlowId.ORDER_SAGA));
        }
        audit(actor, "SAGA_COMPENSATION_FORCED", saga, d.saga(), reason, requestId);
        return d.saga();
    }

    @Override
    @Transactional
    public void retryStep(UUID sagaId, String reason, long expectedVersion, AuditActor actor) {
        retry(sagaId, reason, expectedVersion, actor, null);
    }

    @Override
    @Transactional
    public void compensate(UUID sagaId, String reason, long expectedVersion, AuditActor actor) {
        forceCompensation(sagaId, reason, expectedVersion, actor, null);
    }

    @Override
    @Transactional(readOnly = true)
    public DryRun previewRetry(UUID sagaId, @Nullable Long expectedVersion) {
        SagaInstance saga = sagas.find(sagaId).orElseThrow(() -> ApiProblemException.notFound("saga " + sagaId));
        if (expectedVersion != null && saga.version() != expectedVersion) {
            return DryRun.blocked("conflict-changed", "Saga is now version " + saga.version());
        }
        boolean stuck = saga.status() == SagaStatus.NEEDS_ATTENTION
                || ((saga.status() == SagaStatus.RUNNING || saga.status() == SagaStatus.COMPENSATING)
                && sagas.isOverdue(sagaId));
        SagaStep step = saga.currentStep();
        if (!stuck || step == null) {
            return DryRun.blocked("invalid-state", "Saga is " + saga.status()
                    + "; retry needs NEEDS_ATTENTION or a passed step deadline");
        }
        Optional<StepRecord> last = sagas.latestStep(saga.id(), step);
        UUID commandId = last.map(StepRecord::commandId).orElse(null);
        String effect = step.isSalesforceWrite()
                ? "write the saga outcome to Salesforce " + saga.businessKey() + " again"
                : "re-send " + SagaStepDispatcher.commandType(step).wireName() + " to syncbridge-erp-commands.fifo"
                        + (commandId == null ? " with a new commandId" : " with commandId " + commandId);
        boolean done = last.map(l -> l.status() == StepStatus.SUCCEEDED).orElse(false);
        return DryRun.allowed(java.util.List.of("new attempt of " + step + " with its deadline reset", effect,
                        "saga back to " + (step.isCompensation() ? "COMPENSATING" : "RUNNING")),
                commandId == null ? DryRun.Risk.NONE : DryRun.Risk.IDEMPOTENT_REPLAY,
                commandId == null ? "No earlier attempt reached the ERP."
                        : done ? "step " + step + " already SUCCEEDED for this commandId; the ERP returns its stored "
                        + "result and the replay changes nothing"
                        : "The ERP stores the response for this Idempotency-Key, so an effect already made is "
                        + "returned, not made twice.");
    }

    @Override
    @Transactional(readOnly = true)
    public DryRun previewCompensation(UUID sagaId, @Nullable Long expectedVersion) {
        SagaInstance saga = sagas.find(sagaId).orElseThrow(() -> ApiProblemException.notFound("saga " + sagaId));
        if (expectedVersion != null && saga.version() != expectedVersion) {
            return DryRun.blocked("conflict-changed", "Saga is now version " + saga.version());
        }
        OrderSaga.Decision d;
        try {
            d = OrderSaga.forceCompensation(saga, "dry run");
        } catch (IllegalStateException e) {
            return DryRun.blocked("invalid-state", String.valueOf(e.getMessage()));
        }
        java.util.List<String> effects = new java.util.ArrayList<>();
        effects.add("saga " + saga.businessKey() + " to COMPENSATING");
        if (saga.currentStep() != null) {
            effects.add("close the open attempt of " + saga.currentStep() + "; a late reply to it is ignored");
        }
        if (d.dispatch() != null) {
            effects.add(d.dispatch().isSalesforceWrite() ? "write the failure to Salesforce " + saga.businessKey()
                    : "send " + SagaStepDispatcher.commandType(d.dispatch()).wireName()
                    + " to syncbridge-erp-commands.fifo, then the remaining compensations in reverse");
        }
        return DryRun.allowed(effects, DryRun.Risk.NONE, "Compensations undo only steps that completed; each is sent "
                + "once with its own commandId.");
    }

    private SagaInstance lockChecked(UUID sagaId, long expectedVersion) {
        SagaInstance saga = sagas.lock(sagaId).orElseThrow(() -> ApiProblemException.notFound("saga " + sagaId));
        if (saga.version() != expectedVersion) {
            throw ApiProblemException.conflictChanged("Saga changed since it was read", saga.version());
        }
        if (saga.status().isTerminal()) {
            throw ApiProblemException.invalidState("Saga is " + saga.status());
        }
        return saga;
    }

    private void audit(AuditActor actor, String action, SagaInstance before, SagaInstance after, String reason,
                       @Nullable UUID requestId) {
        audit.append(new AuditEntry(actor, action, "saga", before.id().toString(), reason,
                state(before), state(after), "SUCCEEDED", requestId, before.correlationId()));
    }

    private static String state(SagaInstance s) {
        return "{\"status\":\"" + s.status() + "\",\"currentStep\":\"" + s.currentStep() + "\",\"version\":"
                + s.version() + "}";
    }
}
