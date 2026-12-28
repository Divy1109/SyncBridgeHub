package dev.syncbridge.sync.application;

import dev.syncbridge.platform.domain.ErrorCode;
import dev.syncbridge.sync.domain.ErpProductChange;
import dev.syncbridge.sync.domain.InboundEvent;
import dev.syncbridge.sync.domain.ValidationException;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** MSG-12 {@code ProductUpserted} v1 to {@link ErpProductChange}. */
@Component
public class ErpProductEventTransformer implements Transformer<ErpProductChange> {

    private final JsonMapper json;

    public ErpProductEventTransformer(JsonMapper json) {
        this.json = json;
    }

    @Override
    public TransformKey key() {
        return new TransformKey("ERP_EVENT", "product", 1);
    }

    @Override
    public ErpProductChange transform(InboundEvent event) {
        JsonNode p = json.readTree(event.payloadJson());
        JsonNode active = p.path("active");
        if (!active.isBoolean()) {
            throw ValidationException.of(ErrorCode.VALIDATION_FAILED, "active", "missing");
        }
        String name = ErpEventFields.required(p, "name");
        if (name.length() > 255) {
            throw ValidationException.of(ErrorCode.VALIDATION_FAILED, "name", "longer than 255");
        }
        return new ErpProductChange(ErpEventFields.required(p, "productId"), ErpEventFields.required(p, "sku"), name,
                active.asBoolean(), ErpEventFields.version(p), ErpEventFields.occurredAt(p, event));
    }
}
