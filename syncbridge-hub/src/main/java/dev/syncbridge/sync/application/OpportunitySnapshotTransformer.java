package dev.syncbridge.sync.application;

import static dev.syncbridge.sync.application.JsonFields.text;

import dev.syncbridge.sync.domain.InboundEvent;
import dev.syncbridge.sync.domain.OpportunityChange;
import java.util.HashSet;
import java.util.Set;
import org.springframework.stereotype.Component;
import tools.jackson.databind.DeserializationFeature;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code SF_BACKFILL} Opportunity snapshot (WF-09) → {@link OpportunityChange}. A snapshot says what the stage is,
 * not what changed, so only the stage counts (BR-05 on a live order); an amount change missed in the gap is found by
 * reconciliation (FR-28), and a Closed Won Opportunity without a saga is started there (FR-34).
 */
@Component
public class OpportunitySnapshotTransformer implements Transformer<OpportunityChange> {

    private final JsonMapper json;

    public OpportunitySnapshotTransformer(JsonMapper json) {
        this.json = json;
    }

    @Override
    public TransformKey key() {
        return new TransformKey("SF_BACKFILL", "opportunity", 1);
    }

    @Override
    public OpportunityChange transform(InboundEvent event) {
        var p = json.reader().with(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS).readTree(event.payloadJson());
        String stage = text(p, "StageName");
        Set<String> changed = new HashSet<>();
        if (stage != null) {
            changed.add("StageName");
        }
        var amount = p.path("Amount");
        return new OpportunityChange(event.entityId(), event.eventType(), stage,
                amount.isNumber() ? amount.decimalValue().toPlainString() : null, changed, event.sourceTimestamp(),
                event.commitUser(), event.changeOrigin());
    }
}
