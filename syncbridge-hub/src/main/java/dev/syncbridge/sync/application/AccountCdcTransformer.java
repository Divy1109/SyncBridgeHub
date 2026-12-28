package dev.syncbridge.sync.application;

import static dev.syncbridge.sync.application.JsonFields.text;

import dev.syncbridge.sync.domain.CanonicalAddress;
import dev.syncbridge.sync.domain.CustomerChange;
import dev.syncbridge.sync.domain.InboundEvent;
import java.util.HashSet;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code AccountChangeEvent} → {@link CustomerChange} (docs/12 §2.4). Only groups present in the event are set; for
 * UPDATE the header's {@code changedFields} decides which groups changed, for CREATE every present group counts.
 * State and country prefer the ISO codes ({@code StateCode}, {@code CountryCode}) when the org has picklists.
 */
@Component
public class AccountCdcTransformer implements Transformer<CustomerChange> {

    private final JsonMapper json;

    public AccountCdcTransformer(JsonMapper json) {
        this.json = json;
    }

    @Override
    public TransformKey key() {
        return new TransformKey("SF_CDC", "account", 1);
    }

    @Override
    public CustomerChange transform(InboundEvent event) {
        JsonNode p = json.readTree(event.payloadJson());
        String name = text(p, "Name");
        CanonicalAddress address = address(p.get("ShippingAddress"));
        Set<String> groups = new HashSet<>();
        boolean create = "CREATE".equals(event.eventType());
        if (name != null && (create || event.changedFields().contains("Name"))) {
            groups.add(CustomerChange.GROUP_NAME);
        }
        Set<String> addressFields = create ? null : addressFields(event.changedFields());
        if (address != null && (create || (addressFields == null
                ? event.changedFields().stream().anyMatch(f -> f.startsWith("Shipping"))
                : !addressFields.isEmpty()))) {
            groups.add(CustomerChange.GROUP_SHIPPING_ADDRESS);
        }
        return new CustomerChange(event.entityId(), event.eventType(), name, address, groups, event.sourceTimestamp(),
                event.commitUser(), event.changeOrigin(), addressFields);
    }

    /** FC-49: CDC sends a state code with its country ({@code IN_MH}); SOQL and the order snapshot send {@code MH}. */
    private static @Nullable String withoutCountry(@Nullable String stateCode, @Nullable String country) {
        return stateCode != null && country != null && stateCode.startsWith(country + "_")
                ? stateCode.substring(country.length() + 1) : stateCode;
    }

    /**
     * FC-47: the address keys an UPDATE changed, from {@code ShippingAddress.<Part>} names (CDC sends only those
     * parts). {@code null} when the event names the address only as a whole, so it is read as a whole address.
     * Parts the ERP does not hold (latitude, longitude, geocode accuracy) map to nothing.
     */
    static @Nullable Set<String> addressFields(java.util.List<String> changedFields) {
        Set<String> keys = new HashSet<>();
        boolean parts = false;
        for (String f : changedFields) {
            if (f.startsWith("Shipping") && !f.startsWith("ShippingAddress.")) {
                return null;
            }
            if (f.startsWith("ShippingAddress.")) {
                parts = true;
                String key = PART_KEYS.get(f.substring("ShippingAddress.".length()));
                if (key != null) {
                    keys.add(key);
                }
            }
        }
        return parts ? keys : null;
    }

    private static final java.util.Map<String, String> PART_KEYS = java.util.Map.of("Street", "street",
            "City", "city", "State", "state", "StateCode", "state", "PostalCode", "postal_code",
            "Country", "country", "CountryCode", "country");

    static @Nullable CanonicalAddress address(@Nullable JsonNode a) {
        if (a == null || a.isNull() || a.isMissingNode()) {
            return null;
        }
        String country = text(a, "CountryCode") != null ? text(a, "CountryCode") : text(a, "Country");
        String state = text(a, "StateCode") != null ? withoutCountry(text(a, "StateCode"), country) : text(a, "State");
        return new CanonicalAddress(text(a, "Street"), text(a, "City"), state, text(a, "PostalCode"), country);
    }
}
