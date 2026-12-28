package dev.syncbridge.saga.application;

import dev.syncbridge.erp.api.CommandOutcome;
import dev.syncbridge.erp.api.ErpCommandType;
import dev.syncbridge.erp.port.CommandOutcomeListener;
import dev.syncbridge.platform.api.ClockPort;
import dev.syncbridge.platform.api.FlowControl;
import dev.syncbridge.platform.domain.ErrorCode;
import dev.syncbridge.platform.domain.FlowId;
import dev.syncbridge.saga.domain.OrderSaga;
import dev.syncbridge.saga.domain.SagaInstance;
import dev.syncbridge.saga.domain.SagaOrder;
import dev.syncbridge.saga.domain.SagaStatus;
import dev.syncbridge.saga.domain.SagaStep;
import dev.syncbridge.saga.domain.StepRecord;
import dev.syncbridge.saga.domain.StepStatus;
import dev.syncbridge.saga.port.SagaRepository;
import dev.syncbridge.sfwriter.api.SfWriteOutcome;
import dev.syncbridge.sfwriter.api.SfWriteQueue;
import dev.syncbridge.sfwriter.api.SfWriteRequest;
import dev.syncbridge.sfwriter.api.WriteOrigin;
import dev.syncbridge.sfwriter.port.SfWriteOutcomeListener;
import dev.syncbridge.sfwriter.port.WriteLane;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.EnumSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * WF-03 step 3–6 and WF-04: records each outcome of the saga's ERP commands (TX-05) and Salesforce writes (TX-07),
 * advances the saga and dispatches the next step. Locks the saga (level 6) before its step (level 7). Idempotent by
 * step: an outcome for a step already in a final status, or for a step the saga is no longer waiting for, changes
 * nothing but the log (WF-06).
 */
@Service
public class SagaOutcomeHandler implements CommandOutcomeListener, SfWriteOutcomeListener {

    private static final Logger log = LoggerFactory.getLogger(SagaOutcomeHandler.class);

    private final SagaRepository sagas;
    private final SagaStepDispatcher dispatcher;
    private final SfWriteQueue writes;
    private final FlowControl flows;
    private final SagaSettings settings;
    private final MeterRegistry meters;
    private final JsonMapper json;
    private final ClockPort clock;

    public SagaOutcomeHandler(SagaRepository sagas, SagaStepDispatcher dispatcher, SfWriteQueue writes,
                              FlowControl flows, SagaSettings settings, MeterRegistry meters, JsonMapper json,
                              ClockPort clock) {
        this.clock = clock;
        this.sagas = sagas;
        this.dispatcher = dispatcher;
        this.writes = writes;
        this.flows = flows;
        this.settings = settings;
        this.meters = meters;
        this.json = json;
    }

    @Override
    public Set<ErpCommandType> handles() {
        return EnumSet.of(ErpCommandType.ENSURE_CUSTOMER, ErpCommandType.CREATE_SALES_ORDER,
                ErpCommandType.RESERVE_STOCK, ErpCommandType.CONFIRM_SALES_ORDER,
                ErpCommandType.RELEASE_RESERVATION, ErpCommandType.CANCEL_SALES_ORDER);
    }

    @Override
    public Set<WriteOrigin.Kind> origins() {
        return EnumSet.of(WriteOrigin.Kind.SAGA);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean onOutcome(CommandOutcome o) {
        Optional<StepRecord> found = sagas.stepByCommand(o.commandId());
        if (found.isEmpty()) {
            log.warn("outcome {} for command {} matches no saga step; ignored", o.status(), o.commandId());
            return false;
        }
        String code = o.code() == null ? null : o.code().name();
        return switch (o.status()) {
            case SUCCEEDED -> apply(found.get(), true, o.result(), code, o.detail());
            case BUSINESS_REJECTED, FAILED_PERMANENT -> apply(found.get(), false, o.result(), code, o.detail());
            case FAILED_RETRYABLE -> {
                retryable(found.get(), code, o.detail());
                yield false;
            }
        };
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void onWriteOutcome(SfWriteOutcome o) {
        Optional<StepRecord> found = parse(o.origin().ref()).flatMap(r -> sagas.step(r.sagaId, r.step, r.attempt));
        if (found.isEmpty()) {
            log.warn("write outcome {} for origin {} matches no saga step; ignored", o.status(), o.origin().ref());
            return;
        }
        boolean ok = o.status() == SfWriteOutcome.Status.SUCCEEDED;
        apply(found.get(), ok, Map.of(), ok ? null : o.errorCode(), o.errorMessage());
    }

    private void retryable(StepRecord st, @Nullable String code, @Nullable String detail) {
        SagaInstance saga = sagas.lock(st.sagaId()).orElseThrow();
        StepRecord step = sagas.lockStep(st.id()).orElseThrow();
        if (!step.status().isFinal() && isCurrent(saga, step.step())) {
            sagas.stepFinished(step.id(), StepStatus.FAILED_RETRYABLE, null, code, detail);
        }
    }

    /** @return true if the saga moved */
    private boolean apply(StepRecord st, boolean success, Map<String, String> result, @Nullable String code,
                          @Nullable String detail) {
        SagaInstance saga = sagas.lock(st.sagaId()).orElseThrow();
        StepRecord step = sagas.lockStep(st.id()).orElseThrow();
        if (step.status().isFinal()) {
            log.debug("duplicate outcome for {} ignored", StepRecord.ref(saga.id(), step.step(), step.attempt()));
            return false;
        }
        String resultJson = result.isEmpty() ? null : json.writeValueAsString(result);
        if (!isCurrent(saga, step.step())) {
            sagas.stepFinished(step.id(), StepStatus.IGNORED_LATE, resultJson, code, detail);
            log.info("late outcome for {} ignored: saga is {} at {}", StepRecord.ref(saga.id(), step.step(),
                    step.attempt()), saga.status(), saga.currentStep());
            return false;
        }
        OrderSaga.Decision d;
        SfWriteRequest alongside = null;
        if (success) {
            sagas.stepFinished(step.id(), StepStatus.SUCCEEDED, resultJson, null, null);
            d = OrderSaga.succeeded(saga, step.step(), result);
            if (step.step() == SagaStep.ENSURE_CUSTOMER) {
                alongside = customerIdWrite(d.saga(), StepRecord.ref(saga.id(), step.step(), step.attempt()));
            }
        } else {
            sagas.stepFinished(step.id(), StepStatus.FAILED_PERMANENT, resultJson, code, detail);
            String reason = (code == null ? "FAILED" : code) + (detail == null ? "" : ": " + detail);
            d = OrderSaga.failed(saga, step.step(), reason, salesforceMessage(step.step(), code, detail));
        }
        sagas.update(d.saga(), settings.stepDeadline());
        if (d.dispatch() != null) {
            dispatcher.dispatch(d.saga(), d.dispatch(), alongside, flows.isRunning(FlowId.ORDER_SAGA));
        } else if (alongside != null) {
            writes.enqueue(alongside);
        }
        if (d.saga().status() == SagaStatus.NEEDS_ATTENTION && saga.status() != SagaStatus.NEEDS_ATTENTION) {
            dispatcher.reportAttention(d.saga());
        }
        if (d.saga().status() != saga.status() && (d.saga().status().isTerminal()
                || d.saga().status() == SagaStatus.NEEDS_ATTENTION)) {
            meters.counter("syncbridge.saga.completed", "outcome", d.saga().status().name()).increment();
            log.info("saga {} for {} is {}", saga.id(), saga.businessKey(), d.saga().status());
        }
        return true;
    }

    /** S1 success: tell Salesforce the ERP customer ID (LIVE, the saga does not wait for it). */
    private @Nullable SfWriteRequest customerIdWrite(SagaInstance saga, String ref) {
        SagaOrder order = saga.context().order();
        String customerId = saga.context().erpCustomerId();
        if (order == null || customerId == null) {
            return null;
        }
        // FC-45: the linked Account shows SYNCED and when
        return new SfWriteRequest("Account", order.sfAccountId(), Map.of("SB_ERP_Customer_Id__c", customerId,
                "SB_Sync_Status__c", "SYNCED", "SB_Last_Synced_At__c", clock.now().toString()),
                WriteLane.LIVE, new WriteOrigin(WriteOrigin.Kind.SAGA, ref, false), saga.correlationId());
    }

    private static boolean isCurrent(SagaInstance saga, SagaStep step) {
        return !saga.status().isTerminal() && saga.currentStep() == step;
    }

    /** What C0 writes to {@code SB_Sync_Message__c} (docs/13 §3.4). */
    static String salesforceMessage(SagaStep step, @Nullable String code, @Nullable String detail) {
        if (ErrorCode.ERP_OUT_OF_STOCK.name().equals(code)) {
            // the classifier's detail already reads "Insufficient stock for SKU-… (requested n, available m)"
            return detail == null ? "Insufficient stock." : detail + ".";
        }
        String what = switch (step) {
            case ENSURE_CUSTOMER -> "The ERP customer could not be created";
            case CREATE_ORDER -> "The ERP order could not be created";
            case RESERVE_STOCK -> "Stock could not be reserved";
            case CONFIRM_ORDER -> "The ERP order could not be confirmed";
            default -> "The order could not be completed";
        };
        return what + (detail == null ? (code == null ? "." : " (" + code + ").") : ": " + detail + ".");
    }

    private record Ref(UUID sagaId, SagaStep step, int attempt) {
    }

    private static Optional<Ref> parse(String ref) {
        String[] p = ref.split(":");
        if (p.length != 4 || !p[0].equals("saga")) {
            return Optional.empty();
        }
        try {
            return Optional.of(new Ref(UUID.fromString(p[1]), SagaStep.valueOf(p[2]), Integer.parseInt(p[3])));
        } catch (IllegalArgumentException e) {
            return Optional.empty();
        }
    }
}
