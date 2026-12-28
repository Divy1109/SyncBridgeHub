package dev.syncbridge.sync.application;

import dev.syncbridge.platform.domain.ErrorCode;
import dev.syncbridge.sync.domain.ErpOrderStatusChange;
import dev.syncbridge.sync.domain.InboundEvent;
import dev.syncbridge.sync.domain.OrderStatus;
import dev.syncbridge.sync.domain.ValidationException;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** MSG-10 {@code SalesOrderStatusChanged} v1 to {@link ErpOrderStatusChange}. */
@Component
public class ErpOrderEventTransformer implements Transformer<ErpOrderStatusChange> {

    private final JsonMapper json;

    public ErpOrderEventTransformer(JsonMapper json) {
        this.json = json;
    }

    @Override
    public TransformKey key() {
        return new TransformKey("ERP_EVENT", "sales_order", 1);
    }

    @Override
    public ErpOrderStatusChange transform(InboundEvent event) {
        JsonNode p = json.readTree(event.payloadJson());
        String raw = ErpEventFields.required(p, "status");
        OrderStatus status = OrderStatus.parse(raw);
        if (status == null) {
            throw ValidationException.of(ErrorCode.VALIDATION_FAILED, "status", "unknown order status " + raw);
        }
        String opportunityId = ErpEventFields.required(p, "externalRef");
        if (opportunityId.length() != 18) {
            throw ValidationException.of(ErrorCode.VALIDATION_FAILED, "externalRef", "not an 18-character ID");
        }
        return new ErpOrderStatusChange(ErpEventFields.required(p, "orderId"), opportunityId, status,
                ErpEventFields.version(p), ErpEventFields.occurredAt(p, event), ErpEventFields.causedBy(p));
    }
}
