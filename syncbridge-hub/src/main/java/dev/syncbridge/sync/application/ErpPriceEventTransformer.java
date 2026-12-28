package dev.syncbridge.sync.application;

import dev.syncbridge.platform.domain.ErrorCode;
import dev.syncbridge.platform.domain.Money;
import dev.syncbridge.sync.domain.ErpPriceChange;
import dev.syncbridge.sync.domain.InboundEvent;
import dev.syncbridge.sync.domain.ValidationException;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** MSG-13 {@code PriceChanged} v1 to {@link ErpPriceChange} (integer minor units, never a double). */
@Component
public class ErpPriceEventTransformer implements Transformer<ErpPriceChange> {

    private final JsonMapper json;

    public ErpPriceEventTransformer(JsonMapper json) {
        this.json = json;
    }

    @Override
    public TransformKey key() {
        return new TransformKey("ERP_EVENT", "price", 1);
    }

    @Override
    public ErpPriceChange transform(InboundEvent event) {
        JsonNode p = json.readTree(event.payloadJson());
        Long minor = JsonFields.longValue(p, "listPriceMinor");
        if (minor == null || minor < 0) {
            throw ValidationException.of(ErrorCode.VALIDATION_FAILED, "listPriceMinor", "missing or negative");
        }
        String currency = ErpEventFields.required(p, "currency");
        Money price;
        try {
            price = Money.of(minor, currency);
        } catch (IllegalArgumentException e) {
            throw ValidationException.of(ErrorCode.VALIDATION_FAILED, "currency", "not ISO 4217: " + currency);
        }
        return new ErpPriceChange(ErpEventFields.required(p, "productId"), price, ErpEventFields.version(p),
                ErpEventFields.occurredAt(p, event));
    }
}
