package dev.syncbridge.sync.application;

import static org.assertj.core.api.Assertions.assertThat;

import dev.syncbridge.sync.domain.CanonicalAddress;
import dev.syncbridge.sync.domain.CustomerChange;
import dev.syncbridge.sync.domain.GroupHash;
import dev.syncbridge.sync.domain.GroupState;
import dev.syncbridge.sync.domain.SideState;
import dev.syncbridge.sync.domain.SyncRecord;
import dev.syncbridge.sync.domain.SyncStatus;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** FC-47: CDC sends only the changed parts of the shipping address. */
class PartialAddressTest {

    static final CanonicalAddress KNOWN = new CanonicalAddress("12 Demo Industrial Estate", "Pune", "MH", "411001",
            "IN");
    static final CanonicalAddress PARTIAL = new CanonicalAddress("45 Demo Logistics Park", null, null, "411014", null);

    @Test
    void changedPartsAreNamedByTheirAddressKeysAndGeocodePartsAreIgnored() { // FC-47
        assertThat(AccountCdcTransformer.addressFields(List.of("LastModifiedDate", "ShippingAddress.Street",
                "ShippingAddress.StateCode", "ShippingAddress.Latitude"))).containsExactlyInAnyOrder("street", "state");
        assertThat(AccountCdcTransformer.addressFields(List.of("ShippingAddress.Latitude"))).isEmpty();
        assertThat(AccountCdcTransformer.addressFields(List.of("ShippingStreet"))).as("named as a whole").isNull();
        assertThat(AccountCdcTransformer.addressFields(List.of("Name"))).isNull();
    }

    @Test
    void aCdcStateCodeCarryingTheCountryIsReadAsTheStateAlone() { // FC-49: CDC sent "IN_MH", SOQL returns "MH"
        tools.jackson.databind.JsonNode a = tools.jackson.databind.json.JsonMapper.builder().build().readTree("""
                {"Street":"12 Demo Industrial Estate","City":"Pune","State":"Maharashtra","StateCode":"IN_MH",
                 "PostalCode":"411001","Country":"India","CountryCode":"IN"}""");

        assertThat(AccountCdcTransformer.address(a)).isEqualTo(KNOWN);
    }

    @Test
    void partsTheEventLeftOutComeFromTheLastKnownSalesforceAddress() { // FC-47
        CanonicalAddress whole = AccountChangeHandler.wholeAddress(change(), record(KNOWN));

        assertThat(whole).isEqualTo(new CanonicalAddress("45 Demo Logistics Park", "Pune", "MH", "411014", "IN"));
    }

    @Test
    void withoutAnEarlierValueAPartialAddressIsNotApplied() { // FC-47: never send the ERP an address with gaps
        assertThat(AccountChangeHandler.wholeAddress(change(), null)).isNull();
    }

    private static CustomerChange change() {
        return new CustomerChange("001J000000NwTrAIAQ", "UPDATE", null, PARTIAL, Set.of("shipping_address"), null,
                null, null, Set.of("street", "postal_code"));
    }

    private static SyncRecord record(CanonicalAddress a) {
        String hash = GroupHash.ofAddress(a);
        GroupState g = new GroupState(hash, new SideState(hash, null, null, a.toValues()), null, a.toValues(), null);
        return new SyncRecord(UUID.randomUUID(), "account", "001J000000NwTrAIAQ", "C-000045", SyncStatus.ACTIVE,
                Map.of("shipping_address", g), null, null, 0, null, null);
    }
}
