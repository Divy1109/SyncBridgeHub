package dev.syncbridge.recon;

import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.patchRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static org.assertj.core.api.Assertions.assertThat;

import com.github.tomakehurst.wiremock.stubbing.Scenario;
import dev.syncbridge.recon.domain.ReconRun;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** WF-11 on ERP-owned groups: drift found, re-checked, repaired on the REPAIR lane and verified (FR-28–30, FR-45). */
class ReconciliationIT extends AbstractReconIT {

    private static final String PRICE_KEY = "P-000101:INR";

    private static String sfPrice(String unitPrice) {
        return """
                {"attributes":{"type":"PricebookEntry"},"Id":"01uJ000000PbE101AA","UnitPrice":%s,
                 "SB_ERP_Price_Key__c":"P-000101:INR","SystemModstamp":"%s"}""".formatted(unitPrice, SF_SETTLED);
    }

    private void erpPrice(long minor) {
        String item = """
                {"productId":"P-000101","currency":"INR","listPriceMinor":%d,"version":7,"updatedAt":"%s"}"""
                .formatted(minor, ERP_SETTLED);
        erpPage("/prices", item);
        erpOne("/prices/" + PRICE_KEY, item);
    }

    @Test // TS-012: a planted FIELD_MISMATCH on an ERP-owned price is repaired and closed only after verification
    void plantedPriceMismatchIsAutoRepairedAndVerified() {
        erpPrice(1_300_000L); // ERPADM-08 silent edit: ₹13,000.00 in the ERP, Salesforce still has ₹12,500.00
        sf.stubFor(soql("FROM PricebookEntry").inScenario("price").whenScenarioStateIs(Scenario.STARTED)
                .willReturn(okJson(records(sfPrice("12500.00")))));
        sf.stubFor(soql("FROM PricebookEntry").inScenario("price").whenScenarioStateIs("written")
                .willReturn(okJson(records(sfPrice("13000.00")))));
        sf.stubFor(compositeWrite().inScenario("price").willSetStateTo("written").willReturn(echo()));

        ReconRun run = reconcile("price");

        assertThat(run.status()).isEqualTo(ReconRun.Status.COMPLETED);
        assertThat(run.counters().diffs()).isEqualTo(1);
        assertThat(run.counters().autoRepaired()).isEqualTo(1);
        Map<String, Object> d = diff(run.id());
        assertThat(d).containsEntry("diff_type", "FIELD_MISMATCH").containsEntry("field_group", "list_price")
                .containsEntry("repair_action", "WRITE_TO_SALESFORCE").containsEntry("auto_repairable", true)
                .containsEntry("status", "REPAIR_QUEUED");
        assertThat((String) d.get("details")).contains("\"list_price_minor\": \"1250000\"")
                .contains("\"list_price_minor\": \"1300000\"");

        pumpUntil(() -> diffStatus(d.get("id")).equals("REPAIR_APPLIED"));
        sf.verify(patchRequestedFor(urlPathMatching(".*/composite/sobjects.*"))
                .withRequestBody(containing("\"UnitPrice\":13000.00")));
        assertThat(verifier.pollOnce()).isEqualTo(1);

        Map<String, Object> done = diff(run.id());
        assertThat(done).containsEntry("status", "REPAIRED");
        assertThat(done.get("verified_at")).isNotNull();
        assertThat(jdbc.sql("""
                SELECT details #>> '{verification,sfHash}' = details #>> '{verification,erpHash}'
                  FROM recon.reconciliation_diff WHERE run_id = :run""").param("run", run.id())
                .query(Boolean.class).single()).isTrue();
        assertThat(jdbc.sql("SELECT lane FROM sfwriter.sf_write_request").query(String.class).single())
                .isEqualTo("REPAIR");
    }

    @Test // TS-029: a repair whose value is overwritten before the re-read ends REPAIR_FAILED, never REPAIRED
    void repairOverwrittenBeforeTheReReadEndsRepairFailed() {
        erpPrice(1_300_000L);
        sf.stubFor(soql("FROM PricebookEntry").willReturn(okJson(records(sfPrice("12500.00")))));
        sf.stubFor(compositeWrite().willReturn(echo())); // accepted, then someone in Salesforce sets 12,500 back

        ReconRun run = reconcile("price");
        Object id = diff(run.id()).get("id");
        pumpUntil(() -> diffStatus(id).equals("REPAIR_APPLIED"));
        verifier.pollOnce();

        Map<String, Object> d = diff(run.id());
        assertThat(d).containsEntry("status", "REPAIR_FAILED");
        assertThat(jdbc.sql("""
                SELECT details #>> '{verification,sfHash}' <> details #>> '{verification,erpHash}'
                  FROM recon.reconciliation_diff WHERE id = :id""").param("id", id).query(Boolean.class).single())
                .isTrue();
    }

    @Test // WF-11 errors, CMP-08: an extraction that keeps failing ends the run FAILED with its code and no repairs
    void failedExtractionEndsTheRunFailedWithoutRepairs() {
        erp.stubFor(com.github.tomakehurst.wiremock.client.WireMock.get(
                com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo("/erp/v1/prices"))
                .willReturn(com.github.tomakehurst.wiremock.client.WireMock.aResponse().withStatus(503)));
        sf.stubFor(soql("FROM PricebookEntry").willReturn(okJson(records(sfPrice("12500.00")))));

        ReconRun run = reconcile("price");

        assertThat(run.status()).isEqualTo(ReconRun.Status.FAILED);
        assertThat(run.errorCode()).startsWith("ERP_");
        assertThat(jdbc.sql("SELECT count(*) FROM recon.reconciliation_diff").query(Long.class).single()).isZero();
        assertThat(jdbc.sql("SELECT count(*) FROM sfwriter.sf_write_request").query(Long.class).single()).isZero();
        assertThat(runner.run(new dev.syncbridge.recon.application.ReconciliationRunner.Request(
                ReconRun.Trigger.OPERATOR, java.util.List.of("price"), false, "operator-7", "retry after the outage")))
                .get().extracting(ReconRun::status).isEqualTo(ReconRun.Status.FAILED); // a finished run frees the slot
    }

    @Test // TS-128 (FC-28): records with a running saga or a recent edit are counted as in flight, never diffed
    void inFlightRecordsAreSkipped() {
        String busyOpp = "006J000000Busy01AA";
        String freshOpp = "006J000000Fresh1AA";
        erpPage("/orders", """
                {"id":"SO-000201","externalRef":"%s","status":"CONFIRMED","version":3,"updatedAt":"%s"}"""
                .formatted(busyOpp, ERP_SETTLED), """
                {"id":"SO-000202","externalRef":"%s","status":"SHIPPED","version":4,"updatedAt":"%s"}"""
                .formatted(freshOpp, ERP_SETTLED));
        sf.stubFor(soql("WHERE SB_ERP_Order_Id__c != null").willReturn(okJson(records("""
                {"Id":"%s","SB_ERP_Order_Id__c":"SO-000201","SB_ERP_Order_Status__c":"CREATED",
                 "SystemModstamp":"%s"}""".formatted(busyOpp, SF_SETTLED), """
                {"Id":"%s","SB_ERP_Order_Id__c":"SO-000202","SB_ERP_Order_Status__c":"CONFIRMED",
                 "SystemModstamp":"2026-12-12T09:36:00.000+0000"}""".formatted(freshOpp)))));
        sf.stubFor(soql("WHERE IsWon = true").willReturn(okJson(records())));
        settledRecord("opportunity", busyOpp, "SO-000201");
        jdbc.sql("""
                INSERT INTO saga.saga_instance (id, saga_type, business_key, status, context, correlation_id,
                                                source_inbox_event_id)
                VALUES (:id, 'ORDER', :opp, 'RUNNING', '{}', :corr, 1)""")
                .param("id", UUID.randomUUID()).param("opp", busyOpp).param("corr", UUID.randomUUID()).update();

        ReconRun run = reconcile("opportunity");

        assertThat(run.status()).isEqualTo(ReconRun.Status.COMPLETED);
        assertThat(run.counters().skippedInFlight()).isEqualTo(2);
        assertThat(run.counters().diffs()).isZero();
        assertThat(jdbc.sql("SELECT count(*) FROM recon.reconciliation_diff").query(Long.class).single()).isZero();
    }

    @Test // FC-52, BR-09: an ERP order whose Opportunity was deleted in Salesforce is not "missing in Salesforce"
    void anOrderWhoseOpportunityWasDeletedIsNotWrittenBackToSalesforce() {
        String deleted = "006J000000Gone01AA";
        erpPage("/orders", """
                {"id":"SO-000203","externalRef":"%s","status":"SHIPPED","version":4,"updatedAt":"%s"}"""
                .formatted(deleted, ERP_SETTLED));
        sf.stubFor(soql("WHERE SB_ERP_Order_Id__c != null").willReturn(okJson(records()))); // SOQL omits deleted rows
        sf.stubFor(soql("WHERE IsWon = true").willReturn(okJson(records())));
        settledRecord("opportunity", deleted, "SO-000203");
        jdbc.sql("UPDATE sync.sync_record SET status = 'SF_DELETED' WHERE sf_id = :sf").param("sf", deleted).update();

        ReconRun run = reconcile("opportunity");

        assertThat(run.status()).isEqualTo(ReconRun.Status.COMPLETED);
        assertThat(run.counters().compared()).isEqualTo(1);
        assertThat(run.counters().diffs()).as("deleted on purpose: nothing to repair").isZero();
        sf.verify(0, patchRequestedFor(urlPathMatching(".*/composite/sobjects.*")));
    }
}
