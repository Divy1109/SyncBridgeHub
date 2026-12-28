package dev.syncbridge.sync.application;

import static dev.syncbridge.sync.application.JsonFields.text;

import dev.syncbridge.sync.domain.CanonicalAddress;
import dev.syncbridge.sync.domain.CustomerChange;
import dev.syncbridge.sync.domain.InboundEvent;
import java.util.HashSet;
import java.util.Set;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code SF_BACKFILL} Account snapshot (WF-09) → {@link CustomerChange}: every group the snapshot carries counts as
 * changed, so the normal path compares it with what the hub holds; an address with neither street nor city is left
 * out rather than sent as an empty address. Its source timestamp is {@code SystemModstamp}, so an older snapshot is
 * {@code STALE} (FR-10) and one equal to the applied values changes nothing.
 */
@Component
public class AccountSnapshotTransformer implements Transformer<CustomerChange> {

    private final JsonMapper json;

    public AccountSnapshotTransformer(JsonMapper json) {
        this.json = json;
    }

    @Override
    public TransformKey key() {
        return new TransformKey("SF_BACKFILL", "account", 1);
    }

    @Override
    public CustomerChange transform(InboundEvent event) {
        JsonNode p = json.readTree(event.payloadJson());
        String name = text(p, "Name");
        CanonicalAddress address = AccountCdcTransformer.address(p.get("ShippingAddress"));
        if (address != null && address.street() == null && address.city() == null) {
            address = null;
        }
        Set<String> groups = new HashSet<>();
        if (name != null) {
            groups.add(CustomerChange.GROUP_NAME);
        }
        if (address != null) {
            groups.add(CustomerChange.GROUP_SHIPPING_ADDRESS);
        }
        return new CustomerChange(event.entityId(), event.eventType(), name, address, groups, event.sourceTimestamp(),
                event.commitUser(), event.changeOrigin());
    }
}
