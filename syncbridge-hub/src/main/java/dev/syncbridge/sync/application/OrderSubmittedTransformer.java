package dev.syncbridge.sync.application;

import static dev.syncbridge.sync.application.JsonFields.instant;
import static dev.syncbridge.sync.application.JsonFields.intValue;
import static dev.syncbridge.sync.application.JsonFields.longValue;
import static dev.syncbridge.sync.application.JsonFields.text;

import dev.syncbridge.platform.domain.ErrorCode;
import dev.syncbridge.sync.domain.CanonicalAddress;
import dev.syncbridge.sync.domain.CanonicalOrder;
import dev.syncbridge.sync.domain.InboundEvent;
import dev.syncbridge.sync.domain.RejectedOrder;
import dev.syncbridge.sync.domain.RejectedOrderException;
import dev.syncbridge.sync.domain.ValidationException;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code SB_Order_Submitted__e} v1 → {@link CanonicalOrder} from the snapshot of docs/12 §4.4 (never from separate
 * queries). Validation of BR-02/BR-03 is the builder's.
 */
@Component
public class OrderSubmittedTransformer implements Transformer<CanonicalOrder> {

    private final JsonMapper json;

    public OrderSubmittedTransformer(JsonMapper json) {
        this.json = json;
    }

    @Override
    public TransformKey key() {
        return new TransformKey("SF_PLATFORM_EVENT", "opportunity", 1);
    }

    @Override
    public CanonicalOrder transform(InboundEvent event) {
        JsonNode pe = json.readTree(event.payloadJson());
        String snapshotText = text(pe, "Snapshot_Json__c");
        if (snapshotText == null) {
            throw ValidationException.of(ErrorCode.VALIDATION_FAILED, "Snapshot_Json__c", "missing");
        }
        JsonNode s;
        try {
            s = json.readTree(snapshotText);
        } catch (JacksonException e) {
            throw ValidationException.of(ErrorCode.VALIDATION_FAILED, "Snapshot_Json__c", "not JSON: " + e.getOriginalMessage());
        }
        JsonNode opp = s.path("opportunity");
        JsonNode account = s.path("account");
        JsonNode addr = account.path("shippingAddress");
        String oppId = text(opp, "id");
        if (oppId != null && !oppId.equals(event.entityId())) {
            throw ValidationException.of(ErrorCode.VALIDATION_FAILED, "opportunity.id",
                    "snapshot names " + oppId + " but the event is for " + event.entityId());
        }
        CanonicalOrder.Builder b = CanonicalOrder.builder()
                .externalRef(oppId)
                .customer(text(account, "id"), text(account, "name"), new CanonicalAddress(text(addr, "street"),
                        text(addr, "city"), text(addr, "state"), text(addr, "postalCode"), text(addr, "country")))
                .currency(text(opp, "currencyIsoCode"))
                .declaredAmountMinor(longValue(opp, "amountMinor"))
                .correlationId(event.correlationId())
                .submittedAt(instant(s, "submittedAt"))
                .schemaVersion(1);
        for (JsonNode line : s.path("lines")) {
            b.line(intValue(line, "lineNo"), text(line, "productCode"), text(line, "erpProductId"),
                    longValue(line, "quantity"), longValue(line, "unitPriceMinor"));
        }
        try {
            return b.build();
        } catch (ValidationException e) { // readable snapshot, broken business rule: the saga reports it (BR-02)
            throw new RejectedOrderException(new RejectedOrder(event.entityId(), event.correlationId(),
                    e.violations()));
        }
    }
}
