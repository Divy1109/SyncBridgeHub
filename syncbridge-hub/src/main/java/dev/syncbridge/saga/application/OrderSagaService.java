package dev.syncbridge.saga.application;

import dev.syncbridge.platform.api.FlowControl;
import dev.syncbridge.platform.api.IdGenerator;
import dev.syncbridge.platform.domain.FlowId;
import dev.syncbridge.saga.api.OrderSagas;
import dev.syncbridge.saga.api.OrderSnapshot;
import dev.syncbridge.saga.domain.OrderSaga;
import dev.syncbridge.saga.domain.SagaOrder;
import dev.syncbridge.saga.port.SagaRepository;
import java.util.Objects;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/** WF-03 steps 1–2 inside TX-03: insert the saga under its unique business key, then dispatch its first step. */
@Service
public class OrderSagaService implements OrderSagas {

    private final SagaRepository sagas;
    private final SagaStepDispatcher dispatcher;
    private final FlowControl flows;
    private final IdGenerator ids;
    private final SagaSettings settings;

    public OrderSagaService(SagaRepository sagas, SagaStepDispatcher dispatcher, FlowControl flows, IdGenerator ids,
                            SagaSettings settings) {
        this.sagas = sagas;
        this.dispatcher = dispatcher;
        this.flows = flows;
        this.ids = ids;
        this.settings = settings;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public StartResult start(OrderSnapshot order, long sourceInboxEventId) {
        boolean running = flows.isRunning(FlowId.ORDER_SAGA);
        OrderSaga.Decision d = OrderSaga.start(ids.newId(), toDomain(order), sourceInboxEventId, running);
        if (!sagas.insert(d.saga(), settings.stepDeadline())) {
            return StartResult.DUPLICATE_BUSINESS_KEY;
        }
        dispatcher.dispatch(d.saga(), Objects.requireNonNull(d.dispatch()), null, running);
        return StartResult.STARTED;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public StartResult reject(String opportunityId, UUID correlationId, String failureReason,
                              String salesforceMessage, long sourceInboxEventId) {
        boolean running = flows.isRunning(FlowId.ORDER_SAGA);
        OrderSaga.Decision d = OrderSaga.rejected(ids.newId(), opportunityId, correlationId, failureReason,
                SagaStepDispatcher.cut(salesforceMessage), sourceInboxEventId);
        if (!sagas.insert(d.saga(), settings.stepDeadline())) {
            return StartResult.DUPLICATE_BUSINESS_KEY;
        }
        dispatcher.dispatch(d.saga(), Objects.requireNonNull(d.dispatch()), null, running);
        return StartResult.REJECTED;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean orderLive(String opportunityId) {
        return sagas.statusByBusinessKey(opportunityId).map(s -> switch (s) {
            case STARTED, RUNNING, COMPLETED, NEEDS_ATTENTION -> true;
            case COMPENSATING, COMPENSATED -> false;
        }).orElse(false);
    }

    @Override
    public boolean exists(String opportunityId) {
        return sagas.statusByBusinessKey(opportunityId).isPresent();
    }

    @Override
    public boolean inProgress(String opportunityId) {
        return sagas.statusByBusinessKey(opportunityId).map(s -> switch (s) {
            case STARTED, RUNNING, COMPENSATING -> true;
            case COMPLETED, NEEDS_ATTENTION, COMPENSATED -> false;
        }).orElse(false);
    }

    private static SagaOrder toDomain(OrderSnapshot o) {
        OrderSnapshot.Address a = o.shippingAddress();
        return new SagaOrder(o.opportunityId(), o.sfAccountId(), o.customerName(),
                new SagaOrder.Address(a.street(), a.city(), a.state(), a.postalCode(), a.country()), o.currency(),
                o.totalMinor(), o.lines().stream().map(l -> new SagaOrder.Line(l.lineNo(), l.sku(), l.productId(),
                        l.quantity(), l.unitPriceMinor(), l.lineTotalMinor())).toList(), o.correlationId());
    }
}
