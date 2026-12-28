package dev.syncbridge.sync.application;

import dev.syncbridge.messaging.api.InboxClaim;
import dev.syncbridge.messaging.api.InboxStatus;
import dev.syncbridge.saga.api.OrderSagas;
import dev.syncbridge.saga.api.OrderSnapshot;
import dev.syncbridge.sync.domain.CanonicalAddress;
import dev.syncbridge.sync.domain.CanonicalOrder;
import org.springframework.stereotype.Component;

/**
 * WF-02 step 7 for {@code SB_Order_Submitted__e}: starts the order saga in TX-03 (WF-03). A second event for the same
 * Opportunity finds the saga already there and ends {@code DUPLICATE_BUSINESS_KEY} (BR-01, FC-08).
 */
@Component
public class OrderSubmissionHandler implements InboxHandler<CanonicalOrder> {

    private final OrderSagas sagas;

    public OrderSubmissionHandler(OrderSagas sagas) {
        this.sagas = sagas;
    }

    @Override
    public Class<CanonicalOrder> type() {
        return CanonicalOrder.class;
    }

    @Override
    public Outcome apply(InboxClaim claim, CanonicalOrder order) {
        return switch (sagas.start(snapshot(order), claim.id())) {
            case STARTED, REJECTED -> Outcome.processed("order saga started");
            case DUPLICATE_BUSINESS_KEY -> new Outcome(InboxStatus.DUPLICATE_BUSINESS_KEY,
                    "a saga already exists for " + order.externalRef());
        };
    }

    static OrderSnapshot snapshot(CanonicalOrder o) {
        CanonicalAddress a = o.customer().shippingAddress();
        return new OrderSnapshot(o.externalRef(), o.customer().sfAccountId(), o.customer().name(),
                new OrderSnapshot.Address(a.street(), a.city(), a.state(), a.postalCode(), a.country()),
                o.currency().getCurrencyCode(), o.total().minor(),
                o.lines().stream().map(l -> new OrderSnapshot.Line(l.lineNo(), l.sku(), l.productId(), l.quantity(),
                        l.unitPriceMinor(), l.lineTotalMinor())).toList(),
                o.correlationId());
    }
}
