package dev.syncbridge.sync.application;

import static dev.syncbridge.sync.application.JsonFields.text;

import dev.syncbridge.sync.domain.InboundEvent;
import dev.syncbridge.sync.domain.OpportunityChange;
import java.util.HashSet;
import org.springframework.stereotype.Component;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/** {@code OpportunityChangeEvent} → {@link OpportunityChange} (input to BR-05/BR-06 after Closed Won). */
@Component
public class OpportunityCdcTransformer implements Transformer<OpportunityChange> {

    private final JsonMapper json;

    public OpportunityCdcTransformer(JsonMapper json) {
        this.json = json;
    }

    @Override
    public TransformKey key() {
        return new TransformKey("SF_CDC", "opportunity", 1);
    }

    @Override
    public OpportunityChange transform(InboundEvent event) {
        // numbers as BigDecimal: Amount keeps its exact digits and scale, never a double (docs/18 §5)
        var p = json.reader().with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).readTree(event.payloadJson());
        var amount = p.path("Amount");
        return new OpportunityChange(event.entityId(), event.eventType(), text(p, "StageName"),
                amount.isNumber() ? amount.decimalValue().toPlainString() : text(p, "Amount"),
                new HashSet<>(event.changedFields()), event.sourceTimestamp(), event.commitUser(),
                event.changeOrigin());
    }
}
