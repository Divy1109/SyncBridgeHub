package dev.syncbridge.sync.application;

import dev.syncbridge.messaging.api.InboxClaim;
import dev.syncbridge.messaging.api.InboxStatus;
import dev.syncbridge.saga.api.OrderSagas;
import dev.syncbridge.sync.domain.RejectedOrder;
import org.springframework.stereotype.Component;

/** An order that broke BR-02/BR-03: its saga only reports the failure to Salesforce (C0); no ERP call (TS-002). */
@Component
public class RejectedOrderHandler implements InboxHandler<RejectedOrder> {

    private final OrderSagas sagas;

    public RejectedOrderHandler(OrderSagas sagas) {
        this.sagas = sagas;
    }

    @Override
    public Class<RejectedOrder> type() {
        return RejectedOrder.class;
    }

    @Override
    public Outcome apply(InboxClaim claim, RejectedOrder order) {
        return switch (sagas.reject(order.opportunityId(), order.correlationId(), order.reason(),
                order.salesforceMessage(), claim.id())) {
            case STARTED, REJECTED -> Outcome.processed("order rejected: " + order.reason());
            case DUPLICATE_BUSINESS_KEY -> new Outcome(InboxStatus.DUPLICATE_BUSINESS_KEY,
                    "a saga already exists for " + order.opportunityId());
        };
    }
}
