package dev.syncbridge.saga.domain;

import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * The order saga as a pure state machine (docs/13 §4.1): given the saga and what happened to its current step, the
 * next saga state and the step to dispatch (if any). No I/O; the orchestrator persists and dispatches.
 */
public final class OrderSaga {

    /** The new saga state and the step to dispatch next ({@code null}: wait, or the saga has ended). */
    public record Decision(SagaInstance saga, @Nullable SagaStep dispatch) {
    }

    private OrderSaga() {
    }

    /**
     * WF-03 steps 1–2: {@code RUNNING} with S1 dispatched; with flow {@code order-saga} paused the saga stays
     * {@code STARTED} and S1 waits as {@code PENDING}.
     */
    public static Decision start(UUID id, SagaOrder order, long sourceInboxEventId, boolean flowRunning) {
        SagaInstance s = new SagaInstance(id, order.opportunityId(),
                flowRunning ? SagaStatus.RUNNING : SagaStatus.STARTED, SagaStep.ENSURE_CUSTOMER,
                false, OrderSagaContext.of(order), null, null, order.correlationId(), sourceInboxEventId, 0);
        return new Decision(s, SagaStep.ENSURE_CUSTOMER);
    }

    /** Validation failed: {@code COMPENSATING} straight to C0 (no ERP step ran). */
    public static Decision rejected(UUID id, String opportunityId, UUID correlationId, String failureReason,
                                    String salesforceMessage, long sourceInboxEventId) {
        SagaInstance s = new SagaInstance(id, opportunityId, SagaStatus.COMPENSATING, SagaStep.WRITE_BACK_FAILURE,
                false, OrderSagaContext.rejected(salesforceMessage), failureReason, null, correlationId,
                sourceInboxEventId, 0);
        return new Decision(s, SagaStep.WRITE_BACK_FAILURE);
    }

    /** The current step succeeded; {@code result} carries {@code customerId}, {@code orderId}, {@code reservationId}. */
    public static Decision succeeded(SagaInstance s, SagaStep step, Map<String, String> result) {
        requireCurrent(s, step);
        OrderSagaContext ctx = s.context();
        return switch (step) {
            case ENSURE_CUSTOMER -> next(s, ctx.withErpCustomerId(required(result, "customerId")), SagaStep.CREATE_ORDER);
            case CREATE_ORDER -> next(s, ctx.withErpOrderId(required(result, "orderId")), SagaStep.RESERVE_STOCK);
            case RESERVE_STOCK -> next(s, ctx.withReservationId(required(result, "reservationId")),
                    SagaStep.CONFIRM_ORDER);
            case CONFIRM_ORDER -> new Decision(s.with(SagaStatus.RUNNING, SagaStep.WRITE_BACK, true, ctx,
                    s.failureReason(), null), SagaStep.WRITE_BACK);
            case WRITE_BACK -> new Decision(s.with(SagaStatus.COMPLETED, SagaStep.WRITE_BACK, s.pivotPassed(), ctx,
                    s.failureReason(), null), null);
            case RELEASE_STOCK -> compensateNext(s, ctx, true);
            case CANCEL_ORDER -> new Decision(s.with(SagaStatus.COMPENSATING, SagaStep.WRITE_BACK_FAILURE, false, ctx,
                    s.failureReason(), null), SagaStep.WRITE_BACK_FAILURE);
            case WRITE_BACK_FAILURE -> new Decision(s.with(SagaStatus.COMPENSATED, SagaStep.WRITE_BACK_FAILURE, false,
                    ctx, s.failureReason(), null), null);
        };
    }

    /**
     * The current step was rejected or failed permanently. Before the pivot the saga compensates what succeeded, in
     * reverse (C3 if stock is held, C2 if an order exists, then C0); after the pivot, or when a compensation fails, it
     * needs an operator.
     */
    public static Decision failed(SagaInstance s, SagaStep step, String reason, String salesforceMessage) {
        requireCurrent(s, step);
        if (step.isCompensation() || s.pivotPassed() || step == SagaStep.WRITE_BACK) {
            return new Decision(s.with(SagaStatus.NEEDS_ATTENTION, step, s.pivotPassed(), s.context(),
                    s.failureReason(), step + " failed: " + reason), null);
        }
        OrderSagaContext ctx = s.context().withFailureMessage(salesforceMessage);
        SagaInstance compensating = s.with(SagaStatus.COMPENSATING, step, false, ctx, reason, null);
        return compensateNext(compensating, ctx, false);
    }

    /**
     * WF-14: the current step passed its deadline; the saga waits for an operator with
     * {@code STEP_DEADLINE_EXCEEDED:<step>}. A late outcome of that step still resumes it (FC-26).
     */
    public static SagaInstance overdue(SagaInstance s) {
        if (s.status() != SagaStatus.RUNNING && s.status() != SagaStatus.COMPENSATING) {
            throw new IllegalStateException("Saga " + s.id() + " is " + s.status() + ", not running");
        }
        return s.with(SagaStatus.NEEDS_ATTENTION, s.currentStep(), s.pivotPassed(), s.context(), s.failureReason(),
                "STEP_DEADLINE_EXCEEDED:" + s.currentStep());
    }

    /**
     * API-13: run the current step again; the saga goes back to {@code RUNNING}, or {@code COMPENSATING} for a
     * compensation step, and the attention reason is cleared.
     */
    public static Decision retry(SagaInstance s) {
        SagaStep step = s.currentStep();
        if (s.status().isTerminal() || step == null) {
            throw new IllegalStateException("Saga " + s.id() + " is " + s.status());
        }
        SagaStatus status = step.isCompensation() ? SagaStatus.COMPENSATING : SagaStatus.RUNNING;
        return new Decision(s.with(status, step, s.pivotPassed(), s.context(), s.failureReason(), null), step);
    }

    /**
     * API-14: compensate what succeeded, in reverse, before the pivot only (INV-04). A saga already compensating is
     * retried instead.
     */
    public static Decision forceCompensation(SagaInstance s, String reason) {
        if (s.pivotPassed()) {
            throw new IllegalStateException("The saga has passed its pivot; the ERP order is confirmed");
        }
        SagaStep step = s.currentStep();
        if ((s.status() != SagaStatus.RUNNING && s.status() != SagaStatus.NEEDS_ATTENTION) || step == null
                || step.isCompensation()) {
            throw new IllegalStateException("Saga " + s.id() + " is " + s.status() + " at " + step
                    + "; force compensation needs RUNNING or NEEDS_ATTENTION before any compensation");
        }
        OrderSagaContext ctx = s.context().withFailureMessage("Order cancelled by support.");
        SagaInstance compensating = s.with(SagaStatus.COMPENSATING, step, false, ctx,
                "COMPENSATION_FORCED: " + reason, null);
        return compensateNext(compensating, ctx, false);
    }

    private static Decision compensateNext(SagaInstance s, OrderSagaContext ctx, boolean stockReleased) {
        SagaStep next = !stockReleased && ctx.reservationId() != null ? SagaStep.RELEASE_STOCK
                : ctx.erpOrderId() != null ? SagaStep.CANCEL_ORDER : SagaStep.WRITE_BACK_FAILURE;
        return new Decision(s.with(SagaStatus.COMPENSATING, next, false, ctx, s.failureReason(), null), next);
    }

    private static Decision next(SagaInstance s, OrderSagaContext ctx, SagaStep step) {
        return new Decision(s.with(SagaStatus.RUNNING, step, s.pivotPassed(), ctx, s.failureReason(), null), step);
    }

    private static void requireCurrent(SagaInstance s, SagaStep step) {
        if (s.status().isTerminal() || s.currentStep() != step) {
            throw new IllegalStateException("Saga " + s.id() + " is " + s.status() + " at " + s.currentStep()
                    + ", not waiting for " + step);
        }
    }

    private static String required(Map<String, String> result, String key) {
        String v = result.get(key);
        if (v == null || v.isBlank()) {
            throw new IllegalArgumentException("ERP result has no " + key);
        }
        return v;
    }
}
