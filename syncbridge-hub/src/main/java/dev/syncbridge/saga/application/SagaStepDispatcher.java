package dev.syncbridge.saga.application;

import dev.syncbridge.erp.api.ErpCommandType;
import dev.syncbridge.messaging.api.AppendedMessage;
import dev.syncbridge.messaging.api.Destination;
import dev.syncbridge.messaging.api.OutboxAppender;
import dev.syncbridge.messaging.api.OutboxMessage;
import dev.syncbridge.platform.api.ClockPort;
import dev.syncbridge.saga.domain.OrderSagaContext;
import dev.syncbridge.saga.domain.SagaInstance;
import dev.syncbridge.saga.domain.SagaOrder;
import dev.syncbridge.saga.domain.SagaStep;
import dev.syncbridge.saga.domain.StepRecord;
import dev.syncbridge.saga.domain.StepStatus;
import dev.syncbridge.saga.port.SagaRepository;
import dev.syncbridge.sfwriter.api.SfWriteQueue;
import dev.syncbridge.sfwriter.api.SfWriteRequest;
import dev.syncbridge.sfwriter.api.WriteOrigin;
import dev.syncbridge.sfwriter.port.WriteLane;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Dispatches one step inside the caller's transaction, in lock order: step log (level 7), Salesforce write requests
 * (level 9), outbox (level 10). An ERP step becomes an outbox command in group {@code order:<oppId>}; a write step
 * becomes a LIVE write request whose origin asks for the outcome. With flow {@code order-saga} paused the step is
 * recorded {@code PENDING} and nothing is sent (WF-14 dispatches it after the resume).
 */
@Service
public class SagaStepDispatcher {

    private static final int SF_MESSAGE_MAX = 255;

    private final SagaRepository sagas;
    private final OutboxAppender outbox;
    private final SfWriteQueue writes;
    private final ClockPort clock;
    private final JsonMapper json;

    public SagaStepDispatcher(SagaRepository sagas, OutboxAppender outbox, SfWriteQueue writes, ClockPort clock,
                              JsonMapper json) {
        this.sagas = sagas;
        this.outbox = outbox;
        this.writes = writes;
        this.clock = clock;
        this.json = json;
    }

    /** {@code alongside}: a write the previous step's success queues (S1's Account write), sent in lock order. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void dispatch(SagaInstance saga, SagaStep step, @Nullable SfWriteRequest alongside, boolean flowRunning) {
        send(saga, step, alongside, flowRunning, null);
    }

    /**
     * API-13: a new attempt of {@code step}. An ERP step re-sends its command with {@code commandId} (the previous
     * attempt's), so the ERP answers from its idempotency record if it already acted; null sends a new command.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void redispatch(SagaInstance saga, SagaStep step, @Nullable UUID commandId) {
        send(saga, step, null, true, commandId);
    }

    /** WF-14 sweep with {@code order-saga} running: sends a step recorded {@code PENDING} while the flow was paused. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void dispatchPending(SagaInstance saga, StepRecord pending) {
        String ref = StepRecord.ref(saga.id(), pending.step(), pending.attempt());
        if (pending.step().isSalesforceWrite()) {
            sagas.stepDispatched(pending.id(), null);
            writes.enqueue(new SfWriteRequest("Opportunity", saga.businessKey(), opportunityFields(saga,
                    pending.step()), WriteLane.LIVE, new WriteOrigin(WriteOrigin.Kind.SAGA, ref, true),
                    saga.correlationId()));
            return;
        }
        AppendedMessage m = outbox.append(OutboxMessage.command(commandType(pending.step()).wireName(),
                "order:" + saga.businessKey(), "order", saga.businessKey(), payload(saga, pending.step()).toString(),
                saga.correlationId(), ref));
        sagas.stepDispatched(pending.id(), m.commandId());
    }

    private void send(SagaInstance saga, SagaStep step, @Nullable SfWriteRequest alongside, boolean flowRunning,
                      @Nullable UUID commandId) {
        int attempt = sagas.nextAttempt(saga.id(), step);
        String ref = StepRecord.ref(saga.id(), step, attempt);
        if (step.isSalesforceWrite()) {
            Map<String, @Nullable Object> fields = opportunityFields(saga, step);
            sagas.insertStep(saga.id(), step, attempt, flowRunning ? StepStatus.DISPATCHED : StepStatus.PENDING,
                    json.writeValueAsString(fields));
            if (alongside != null) {
                writes.enqueue(alongside);
            }
            if (flowRunning) {
                writes.enqueue(new SfWriteRequest("Opportunity", saga.businessKey(), fields, WriteLane.LIVE,
                        new WriteOrigin(WriteOrigin.Kind.SAGA, ref, true), saga.correlationId()));
            }
            return;
        }
        ErpCommandType type = commandType(step);
        ObjectNode payload = payload(saga, step);
        long stepId = sagas.insertStep(saga.id(), step, attempt, StepStatus.PENDING, summary(payload).toString());
        if (alongside != null) {
            writes.enqueue(alongside);
        }
        if (flowRunning) {
            AppendedMessage m = outbox.append(new OutboxMessage(Destination.ERP_COMMANDS, type.wireName(),
                    "order:" + saga.businessKey(), "order", saga.businessKey(), payload.toString(),
                    saga.correlationId(), ref, commandId, null));
            sagas.stepDispatched(stepId, m.commandId());
        }
    }

    /**
     * Tells the user the order needs support (docs/13 §3.4 {@code NEEDS_ATTENTION} row, WF-14 step 3): a LIVE write with
     * no outcome wanted, so it never moves the saga.
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void reportAttention(SagaInstance saga) {
        OrderSagaContext ctx = saga.context();
        String what = saga.attentionReason() == null ? "the order stopped" : saga.attentionReason();
        String message = (saga.pivotPassed() && ctx.erpOrderId() != null
                ? "Confirmed in ERP as " + ctx.erpOrderId() + "; " : "Order needs attention: ") + what
                + ". Support has been alerted.";
        Map<String, @Nullable Object> f = new LinkedHashMap<>();
        if (ctx.erpOrderId() != null && saga.pivotPassed()) {
            f.put("SB_ERP_Order_Id__c", ctx.erpOrderId());
        }
        f.put("SB_Sync_Status__c", "NEEDS_ATTENTION");
        f.put("SB_Sync_Message__c", cut(message));
        f.put("SB_Last_Synced_At__c", clock.now().toString());
        f.put("SB_Correlation_Id__c", saga.correlationId().toString());
        writes.enqueue(new SfWriteRequest("Opportunity", saga.businessKey(), f, WriteLane.LIVE,
                new WriteOrigin(WriteOrigin.Kind.SAGA, "saga:" + saga.id() + ":attention", false),
                saga.correlationId()));
    }

    static ErpCommandType commandType(SagaStep step) {
        return switch (step) {
            case ENSURE_CUSTOMER -> ErpCommandType.ENSURE_CUSTOMER;
            case CREATE_ORDER -> ErpCommandType.CREATE_SALES_ORDER;
            case RESERVE_STOCK -> ErpCommandType.RESERVE_STOCK;
            case CONFIRM_ORDER -> ErpCommandType.CONFIRM_SALES_ORDER;
            case RELEASE_STOCK -> ErpCommandType.RELEASE_RESERVATION;
            case CANCEL_ORDER -> ErpCommandType.CANCEL_SALES_ORDER;
            case WRITE_BACK, WRITE_BACK_FAILURE -> throw new IllegalArgumentException(step + " is a Salesforce write");
        };
    }

    /** MSG-01–MSG-06 payloads (docs/12 §4.3, ERPAPI-01/04 bodies). */
    private ObjectNode payload(SagaInstance saga, SagaStep step) {
        OrderSagaContext ctx = saga.context();
        ObjectNode p = json.createObjectNode();
        switch (step) {
            case ENSURE_CUSTOMER -> {
                SagaOrder o = order(saga);
                p.put("sfAccountId", o.sfAccountId());
                p.put("name", o.customerName());
                p.set("shippingAddress", address(o.shippingAddress()));
            }
            case CREATE_ORDER -> {
                SagaOrder o = order(saga);
                p.put("externalRef", o.opportunityId());
                p.put("customerId", Objects.requireNonNull(ctx.erpCustomerId(), "erpCustomerId"));
                p.put("currency", o.currency());
                p.set("shippingAddress", address(o.shippingAddress()));
                ArrayNode lines = p.putArray("lines");
                for (SagaOrder.Line l : o.lines()) {
                    lines.addObject().put("lineNo", l.lineNo()).put("productId", l.productId()).put("sku", l.sku())
                            .put("quantity", l.quantity()).put("unitPriceMinor", l.unitPriceMinor());
                }
            }
            case RESERVE_STOCK -> p.put("erpOrderId", Objects.requireNonNull(ctx.erpOrderId(), "erpOrderId"));
            case CONFIRM_ORDER -> p.put("erpOrderId", Objects.requireNonNull(ctx.erpOrderId(), "erpOrderId"))
                    .put("reservationId", Objects.requireNonNull(ctx.reservationId(), "reservationId"));
            case RELEASE_STOCK -> p.put("reservationId", Objects.requireNonNull(ctx.reservationId(), "reservationId"));
            case CANCEL_ORDER -> p.put("erpOrderId", Objects.requireNonNull(ctx.erpOrderId(), "erpOrderId"))
                    .put("reason", saga.failureReason() == null ? "saga compensation" : saga.failureReason());
            case WRITE_BACK, WRITE_BACK_FAILURE -> throw new IllegalArgumentException(step + " is a Salesforce write");
        }
        return p;
    }

    /** S5 and C0 fields (docs/12 §2.4 "ERP → Salesforce", docs/13 §3.4). */
    private Map<String, @Nullable Object> opportunityFields(SagaInstance saga, SagaStep step) {
        OrderSagaContext ctx = saga.context();
        Map<String, @Nullable Object> f = new LinkedHashMap<>();
        if (step == SagaStep.WRITE_BACK) {
            f.put("SB_ERP_Order_Id__c", Objects.requireNonNull(ctx.erpOrderId(), "erpOrderId"));
            f.put("SB_Sync_Status__c", "SYNCED");
            f.put("SB_Sync_Message__c", null);
        } else {
            String message = ctx.failureMessage() == null ? "Order could not be created in the ERP."
                    : ctx.failureMessage();
            if (ctx.erpOrderId() != null) {
                message = message + " ERP order " + ctx.erpOrderId() + " cancelled.";
            }
            f.put("SB_Sync_Status__c", "FAILED");
            f.put("SB_Sync_Message__c", cut(message));
        }
        f.put("SB_Last_Synced_At__c", clock.now().toString());
        f.put("SB_Correlation_Id__c", saga.correlationId().toString());
        return f;
    }

    /** ENT-11 keeps a masked summary: identifiers and counts, never the customer's name or address (PII). */
    private ObjectNode summary(ObjectNode payload) {
        ObjectNode summary = payload.deepCopy();
        summary.remove("name");
        summary.remove("shippingAddress");
        if (summary.has("lines")) {
            summary.put("lines", summary.path("lines").size());
        }
        return summary;
    }

    private ObjectNode address(SagaOrder.Address a) {
        ObjectNode n = json.createObjectNode();
        n.put("street", a.street());
        n.put("city", a.city());
        n.put("state", a.state());
        n.put("postalCode", a.postalCode());
        n.put("country", a.country());
        return n;
    }

    private static SagaOrder order(SagaInstance saga) {
        return Objects.requireNonNull(saga.context().order(), "saga " + saga.id() + " has no order snapshot");
    }

    static String cut(String s) {
        return s.length() <= SF_MESSAGE_MAX ? s : s.substring(0, SF_MESSAGE_MAX - 1) + "…";
    }
}
