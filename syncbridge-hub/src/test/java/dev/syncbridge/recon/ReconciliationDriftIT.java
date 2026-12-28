package dev.syncbridge.recon;

import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.patchRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.github.tomakehurst.wiremock.stubbing.Scenario;
import dev.syncbridge.fixtures.Northwind;
import dev.syncbridge.platform.api.AuditActor;
import dev.syncbridge.platform.domain.ErrorCode;
import dev.syncbridge.platform.domain.SyncBridgeException;
import dev.syncbridge.recon.application.RepairService;
import dev.syncbridge.recon.domain.ReconRun;
import dev.syncbridge.sync.application.ConflictResolutionService;
import dev.syncbridge.sync.domain.CanonicalAddress;
import dev.syncbridge.sync.domain.ConflictCase;
import dev.syncbridge.sync.domain.GroupHash;
import dev.syncbridge.sync.domain.GroupState;
import dev.syncbridge.sync.domain.SideState;
import dev.syncbridge.sync.domain.SyncRecord;
import dev.syncbridge.sync.domain.SyncStatus;
import dev.syncbridge.sync.port.SyncRecordRepository;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** FC-35: data changed in the ERP outside the integration, on a two-way group (FR-28, FR-30, FR-45). */
class ReconciliationDriftIT extends AbstractReconIT {

    private static final String ACCOUNT = Northwind.ACCOUNT_NORTHWIND;
    private static final String CUSTOMER = "C-000045";
    private static final CanonicalAddress AGREED = new CanonicalAddress("14 Harbour Road", "Pune", "MH", "411001", "IN");
    private static final AuditActor OPERATOR = new AuditActor("USER", "005J0000001OpsrAAA", "Ops User",
            "SB_OPERATOR");

    @Autowired
    SyncRecordRepository records;
    @Autowired
    ConflictResolutionService resolutions;

    /** As an org with state and country picklists answers: names in State/Country, ISO codes in the Code fields. */
    private static String sfAccount(String street, String city) {
        return """
                {"attributes":{"type":"Account"},"Id":"%s","Name":"Northwind Traders","ShippingStreet":"%s",
                 "ShippingCity":"%s","ShippingState":"Maharashtra","ShippingStateCode":"MH",
                 "ShippingPostalCode":"411001","ShippingCountry":"India","ShippingCountryCode":"IN",
                 "SB_ERP_Customer_Id__c":"%s","SystemModstamp":"%s"}"""
                .formatted(ACCOUNT, street, city, CUSTOMER, SF_SETTLED);
    }

    private void agreedRecord() {
        String hash = GroupHash.ofAddress(AGREED);
        String ts = T.minusSeconds(7200).toString();
        GroupState agreed = new GroupState(hash, new SideState(hash, ts, ts, AGREED.toValues()),
                new SideState(hash, ts, "3", AGREED.toValues()), AGREED.toValues(), null);
        tx.executeWithoutResult(s -> records.insert(new SyncRecord(UUID.randomUUID(), "account", ACCOUNT, CUSTOMER,
                SyncStatus.ACTIVE, Map.of("shipping_address", agreed), ts, 3L, 0, null, UUID.randomUUID())));
        jdbc.sql("UPDATE sync.sync_record SET updated_at = now() - interval '2 hours'").update();
    }

    @Test // FC-51: the org's state and country names are not drift; the ISO codes are compared
    void anAccountInSyncIsNotReportedWhenSalesforceHasStateAndCountryPicklists() {
        agreedRecord();
        String customer = """
                {"id":"%s","externalRef":"%s","name":"Northwind Traders","shippingAddress":{"street":"14 Harbour Road",
                 "city":"Pune","state":"MH","postalCode":"411001","country":"IN"},"version":3,"updatedAt":"%s"}"""
                .formatted(CUSTOMER, ACCOUNT, ERP_SETTLED);
        erpPage("/customers", customer);
        erpOne("/customers/" + CUSTOMER, customer);
        sf.stubFor(soql("FROM Account").willReturn(okJson(records(sfAccount("14 Harbour Road", "Pune")))));

        ReconRun run = reconcile("account");

        assertThat(run.counters().compared()).isEqualTo(1);
        assertThat(run.counters().diffs()).isZero();
    }

    @Test // TS-135: a silent ERP edit is reported with both values, not auto-repaired, and repaired by an operator
    void silentErpEditIsFoundAndNotAutoRepaired() {
        agreedRecord();
        String customer = """
                {"id":"%s","externalRef":"%s","name":"Northwind Traders","shippingAddress":{"street":"9 Mill Road",
                 "city":"Nashik","state":"MH","postalCode":"411001","country":"IN"},"version":4,"updatedAt":"%s"}"""
                .formatted(CUSTOMER, ACCOUNT, ERP_SETTLED); // ERPADM-08: edited in the ERP, no event
        erpPage("/customers", customer);
        erpOne("/customers/" + CUSTOMER, customer);
        sf.stubFor(soql("FROM Account").inScenario("account").whenScenarioStateIs(Scenario.STARTED)
                .willReturn(okJson(records(sfAccount("14 Harbour Road", "Pune")))));
        sf.stubFor(soql("FROM Account").inScenario("account").whenScenarioStateIs("written")
                .willReturn(okJson(records(sfAccount("9 Mill Road", "Nashik")))));
        sf.stubFor(compositeWrite().inScenario("account").willSetStateTo("written").willReturn(echo()));

        ReconRun run = reconcile("account");

        assertThat(run.counters().diffs()).isEqualTo(1);
        assertThat(run.counters().autoRepaired()).isZero();
        Map<String, Object> d = diff(run.id());
        assertThat(d).containsEntry("diff_type", "FIELD_MISMATCH").containsEntry("field_group", "shipping_address")
                .containsEntry("repair_action", "NONE").containsEntry("auto_repairable", false)
                .containsEntry("status", "OPEN");
        assertThat((String) d.get("details")).contains("\"city\": \"Pune\"").contains("\"city\": \"Nashik\"");
        sf.verify(0, patchRequestedFor(urlPathMatching(".*/composite/sobjects.*")));

        UUID diffId = (UUID) d.get("id");
        assertThatThrownBy(() -> repairs.repair(diffId, "operator-7", "too short"))
                .isInstanceOfSatisfying(SyncBridgeException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.VALIDATION_FAILED));
        assertThat(repairs.repair(diffId, "operator-7", "ERP address confirmed by the customer"))
                .isEqualTo(RepairService.Result.QUEUED);
        Map<String, Object> c = jdbc.sql("""
                SELECT id, version, status, erp_values::text AS erp FROM sync.conflict_case""").query().singleRow();
        assertThat(diff(run.id())).containsEntry("status", "REPAIR_QUEUED")
                .containsEntry("repair_ref", "conflict:" + c.get("id"));
        assertThat((String) c.get("erp")).contains("Nashik");
        assertThat(verifier.pollOnce()).isZero(); // the case is still open: nothing to verify yet

        resolutions.resolve((UUID) c.get("id"), (Long) c.get("version"), ConflictCase.Choice.TAKE_ERP, null,
                "ERP address confirmed by the customer", OPERATOR);
        pumpUntil(() -> jdbc.sql("SELECT count(*) FROM sfwriter.sf_write_request WHERE status = 'SUCCEEDED'")
                .query(Long.class).single() == 1);
        sf.verify(1, patchRequestedFor(urlPathMatching(".*/composite/sobjects.*"))
                .withRequestBody(matchingJsonPath("$.records[0].ShippingCity", equalTo("Nashik"))));
        pumpUntil(() -> {
            verifier.pollOnce();
            return !diffStatus(diffId).startsWith("REPAIR_") || diffStatus(diffId).equals("REPAIR_FAILED");
        });
        Map<String, Object> done = diff(run.id());
        assertThat(done).as(() -> done + " record " + jdbc.sql("SELECT group_state::text FROM sync.sync_record")
                .query(String.class).single()).containsEntry("status", "REPAIRED");
        assertThat(done.get("verified_at")).isNotNull();
    }
}
