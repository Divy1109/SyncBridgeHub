package dev.syncbridge.sync;

import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.patchRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.putRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import dev.syncbridge.erp.api.CommandOutcome;
import dev.syncbridge.erp.api.ErpCommandType;
import dev.syncbridge.erp.application.CommandOutcomeDispatcher;
import dev.syncbridge.sync.domain.CanonicalAddress;
import dev.syncbridge.sync.domain.GroupHash;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** T-5.2: the shipping address both ways (UC-07, UC-08, FR-12). */
class AddressSyncIT extends AbstractAddressIT {

    @Autowired
    CommandOutcomeDispatcher outcomes;

    @Test
    void salesforceAddressEditReachesTheErpWithIfMatch() { // TS-005, UC-07, ERPAPI-03
        erpAnswersAddress(200, customer(B, 4));

        long edit = salesforceEdit("addr-1", T, "005J0000001PriyAAA", UI_ORIGIN, B);

        pumpUntil(() -> erpVersion() == 4 && groupField("erpInFlight") == null);
        erp.verify(1, putRequestedFor(urlEqualTo(ADDRESS_PUT)).withHeader("If-Match", equalTo("\"3\""))
                .withRequestBody(matchingJsonPath("$.street", equalTo("7 Dock Street")))
                .withRequestBody(matchingJsonPath("$.country", equalTo("IN"))));
        assertThat(inboxStatus(edit)).isEqualTo("PROCESSED");
        assertThat(groupField("baseHash")).as("both sides hold B: the base moved").isEqualTo(GroupHash.ofAddress(B));
        assertThat(groupField("pending")).isEqualTo("{}");
        sf.verify(0, patchRequestedFor(urlEqualTo(COMPOSITE)));
    }

    @Test
    void aSalesforceEditCarryingOnlyTheChangedPartsSendsTheWholeAddress() { // FC-47: CDC sends changed parts only
        erpAnswersAddress(200, customer(A, 4));
        String payload = """
                {"ChangeEventHeader":{"entityName":"Account","recordIds":["%s"],"changeType":"UPDATE",
                 "commitTimestamp":%d,"commitUser":"005J0000001PriyAAA"},"ShippingAddress":{"Street":"45 Demo Park",
                 "City":null,"State":null,"PostalCode":"411014","Country":null,"StateCode":null,"CountryCode":null}}"""
                .formatted(ACCOUNT, T.toEpochMilli());
        tx.executeWithoutResult(s -> inbox.store(java.util.List.of(new dev.syncbridge.messaging.api.NewInboxEvent(
                dev.syncbridge.messaging.api.InboxSource.SF_CDC, "addr-partial", "/data/AccountChangeEvent", null,
                "account", ACCOUNT, "UPDATE", T, null, "005J0000001PriyAAA", UI_ORIGIN,
                java.util.List.of("LastModifiedDate", "ShippingAddress.Street", "ShippingAddress.PostalCode"),
                "AccountChangeEvent-v1", payload, UUID.randomUUID(),
                dev.syncbridge.messaging.api.InboxStatus.RECEIVED, null, null))));

        pumpUntil(() -> erpVersion() == 4 && groupField("erpInFlight") == null);
        erp.verify(1, putRequestedFor(urlEqualTo(ADDRESS_PUT))
                .withRequestBody(matchingJsonPath("$.street", equalTo("45 Demo Park")))
                .withRequestBody(matchingJsonPath("$.city", equalTo("Pune")))
                .withRequestBody(matchingJsonPath("$.state", equalTo("MH")))
                .withRequestBody(matchingJsonPath("$.postalCode", equalTo("411014")))
                .withRequestBody(matchingJsonPath("$.country", equalTo("IN"))));
    }

    @Test
    void erpAddressEditReachesSalesforceAndItsCdcEchoIsSuppressed() { // TS-006, UC-08, FR-05
        salesforceAccepts();

        long edit = erpEdit(UUID.randomUUID(), T, 4, C, null);

        pumpUntil(() -> GroupHash.ofAddress(C).equals(groupField("baseHash")));
        sf.verify(1, patchRequestedFor(urlEqualTo(COMPOSITE))
                .withRequestBody(matchingJsonPath("$.records[0].ShippingStreet", equalTo("22 Canal Lane")))
                .withRequestBody(matchingJsonPath("$.records[0].ShippingCountryCode", equalTo("IN"))));
        assertThat(inboxStatus(edit)).isEqualTo("PROCESSED");
        assertThat(erpVersion()).isEqualTo(4);

        long echo = salesforceEdit("addr-echo", T.plusSeconds(2), INTEGRATION_USER, HUB_ORIGIN, C);
        pumpUntil(() -> inboxStatus(echo).equals("ECHO"));
        erp.verify(0, putRequestedFor(urlEqualTo(ADDRESS_PUT)));
    }

    @Test
    void staleIfMatchIsResentWithTheCurrentVersionWhenTheErpAddressDidNotChange() { // FR-12, docs/12 §3 MSG-07
        // the ERP moved to version 5 without an address change (a name edit): the hub's value still stands
        erp.stubFor(com.github.tomakehurst.wiremock.client.WireMock.put(urlEqualTo(ADDRESS_PUT))
                .withHeader("If-Match", equalTo("\"3\""))
                .willReturn(com.github.tomakehurst.wiremock.client.WireMock.aResponse().withStatus(412)
                        .withHeader("Content-Type", "application/problem+json").withBody(versionMismatch(A, 5))));
        erp.stubFor(com.github.tomakehurst.wiremock.client.WireMock.put(urlEqualTo(ADDRESS_PUT))
                .withHeader("If-Match", equalTo("\"5\""))
                .willReturn(com.github.tomakehurst.wiremock.client.WireMock.aResponse().withStatus(200)
                        .withHeader("Content-Type", "application/json").withBody(customer(B, 6))));

        salesforceEdit("addr-2", T, "005J0000001PriyAAA", UI_ORIGIN, B);

        pumpUntil(() -> erpVersion() == 6);
        erp.verify(1, putRequestedFor(urlEqualTo(ADDRESS_PUT)).withHeader("If-Match", equalTo("\"5\"")));
        assertThat(openCases()).isZero();
        assertThat(groupField("baseHash")).isEqualTo(GroupHash.ofAddress(B));
    }

    @Test
    void ensureCustomerOutcomeLinksTheAccountAndSeedsTheBase() { // T-5.2: base set when the customer is linked
        String account = "001J000000NewAcAAA";
        CanonicalAddress a = new CanonicalAddress("1 Mill Lane", "Pune", "MH", "411002", "IN");
        Map<String, String> result = new java.util.LinkedHashMap<>(Map.of("customerId", "C-000099",
                "externalRef", account, "version", "1"));
        a.toValues().forEach((k, v) -> result.put("shippingAddress." + (k.equals("postal_code") ? "postalCode" : k),
                v));
        CommandOutcome o = new CommandOutcome(UUID.randomUUID(), ErpCommandType.ENSURE_CUSTOMER,
                CommandOutcome.Status.SUCCEEDED, null, result, null, UUID.randomUUID(), null, null, "006J00000Opp1AAA",
                1);

        // no saga owns this command: the owner reports it as unmatched, the observer still links the Account
        tx.executeWithoutResult(s -> outcomes.dispatch(o));
        tx.executeWithoutResult(s -> outcomes.dispatch(o));

        Map<String, Object> row = jdbc.sql("""
                SELECT erp_id, erp_version, status, version, group_state #>> '{shipping_address,baseHash}' AS base
                  FROM sync.sync_record WHERE sf_id = :id""").param("id", account).query().singleRow();
        assertThat(row).containsEntry("erp_id", "C-000099").containsEntry("erp_version", 1L)
                .containsEntry("status", "ACTIVE").containsEntry("base", GroupHash.ofAddress(a))
                .as("the repeat changed nothing").containsEntry("version", 0L);
    }
}
