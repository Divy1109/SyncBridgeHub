package dev.syncbridge.recon;

import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static org.assertj.core.api.Assertions.assertThat;

import dev.syncbridge.fixtures.Northwind;
import dev.syncbridge.recon.domain.ReconRun;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** FC-30 / FR-34: an Opportunity won while the kill switch was off has no saga until reconciliation starts it. */
class MissingSagaIT extends AbstractReconIT {

    private static final String OPP = Northwind.OPPORTUNITY_WORKED;

    @Test // TS-130 (hub part): MISSING_SAGA is found, the order event is stored, the saga starts and is verified
    void reconciliationStartsMissedOrder() {
        erpPage("/orders");
        sf.stubFor(soql("WHERE SB_ERP_Order_Id__c != null").willReturn(okJson(records())));
        sf.stubFor(soql("WHERE IsWon = true").willReturn(okJson(records("""
                {"Id":"%s","SB_Sync_Status__c":null,"LastModifiedDate":"%s","SystemModstamp":"%s"}"""
                .formatted(OPP, SF_SETTLED, SF_SETTLED)))));
        sf.stubFor(soql("FROM Opportunity WHERE Id = ").willReturn(okJson(records("""
                {"attributes":{"type":"Opportunity"},"Id":"%s","Name":"Northwind Traders - pump order",
                 "CloseDate":"2026-12-12","Amount":132200.00,"AccountId":"%s",
                 "Account":{"attributes":{"type":"Account"},"Name":"Northwind Traders",
                  "ShippingStreet":"14 Harbour Road","ShippingCity":"Pune","ShippingState":"Maharashtra",
                  "ShippingStateCode":"MH","ShippingPostalCode":"411001","ShippingCountry":"India",
                  "ShippingCountryCode":"IN"},"LastModifiedById":"%s"}"""
                .formatted(OPP, Northwind.ACCOUNT_NORTHWIND, Northwind.USER_SUBMITTER)))));
        sf.stubFor(soql("FROM OpportunityLineItem").willReturn(okJson(records("""
                {"Id":"00kJ000000Line1AAA","Quantity":10.0,"UnitPrice":12500.00,
                 "Product2":{"ProductCode":"SKU-PUMP-100","SB_ERP_Product_Id__c":"P-000101"}}""", """
                {"Id":"00kJ000000Line2AAA","Quantity":4.0,"UnitPrice":1800.00,
                 "Product2":{"ProductCode":"SKU-VALVE-020","SB_ERP_Product_Id__c":"P-000102"}}"""))));

        ReconRun run = reconcile("opportunity");

        assertThat(run.counters().diffs()).isEqualTo(1);
        assertThat(run.counters().autoRepaired()).isEqualTo(1);
        Map<String, Object> d = diff(run.id());
        assertThat(d).containsEntry("diff_type", "MISSING_SAGA").containsEntry("repair_action", "START_SAGA")
                .containsEntry("auto_repairable", true).containsEntry("status", "REPAIR_QUEUED")
                .containsEntry("repair_ref", "inbox:recon:" + d.get("id"));
        assertThat(jdbc.sql("""
                SELECT event_type FROM messaging.inbox_event WHERE source = 'SF_PLATFORM_EVENT' AND entity_id = :o""")
                .param("o", OPP).query(String.class).single()).isEqualTo("ORDER_SUBMITTED");
        assertThat(jdbc.sql("""
                SELECT payload::text FROM messaging.inbox_event WHERE source = 'SF_PLATFORM_EVENT' AND entity_id = :o""")
                .param("o", OPP).query(String.class).single()).as("FC-51: the ERP takes ISO codes")
                .doesNotContain("Maharashtra").doesNotContain("India");

        processor.pollOnce("test-inbox");
        assertThat(jdbc.sql("""
                SELECT context::text FROM saga.saga_instance WHERE business_key = :o""").param("o", OPP)
                .query(String.class).single()).contains(String.valueOf(Northwind.WORKED_TOTAL_MINOR));
        assertThat(verifier.pollOnce()).isEqualTo(1);
        assertThat(diff(run.id())).containsEntry("status", "REPAIRED");

        ReconRun again = reconcile("opportunity"); // the saga exists now: nothing to report, nothing repeated
        assertThat(again.counters().diffs()).isZero();
        assertThat(jdbc.sql("SELECT count(*) FROM saga.saga_instance").query(Long.class).single()).isEqualTo(1);
    }
}
