package dev.syncbridge.sync;

import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.patchRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.putRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import dev.syncbridge.platform.api.AuditActor;
import dev.syncbridge.platform.domain.ErrorCode;
import dev.syncbridge.platform.domain.SyncBridgeException;
import dev.syncbridge.sync.application.ConflictResolutionService;
import dev.syncbridge.sync.domain.ConflictCase;
import dev.syncbridge.sync.domain.GroupHash;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** FC-20 and FR-13: concurrent address edits open a case and write nothing; an operator then decides (API-23). */
class AddressConflictIT extends AbstractAddressIT {

    private static final AuditActor OPERATOR = new AuditActor("USER", "005J0000001OpsrAAA", "Ops User", "SB_OPERATOR");

    @Autowired
    ConflictResolutionService resolutions;

    /** Both edits reach the inbox before the hub sends anything (500 ms apart, inside the 2 s tolerance). */
    private void bothEditsArrive(boolean salesforceFirst) {
        long first;
        long second;
        if (salesforceFirst) {
            first = salesforceEdit("addr-c1", T, "005J0000001PriyAAA", UI_ORIGIN, B);
            second = erpEdit(UUID.randomUUID(), T.plusMillis(500), 4, C, null);
        } else {
            first = erpEdit(UUID.randomUUID(), T.plusMillis(500), 4, C, null);
            second = salesforceEdit("addr-c1", T, "005J0000001PriyAAA", UI_ORIGIN, B);
        }
        await().atMost(Duration.ofSeconds(10)).until(() -> {
            processor.pollOnce("test-inbox");
            return !inboxStatus(first).equals("RECEIVED") && !inboxStatus(second).equals("RECEIVED");
        });
        erpAnswersAddress(412, versionMismatch(C, 4)); // the ERP refuses the hub's If-Match "3": it is at C, v4
        salesforceAccepts();
        pumpUntil(() -> unpublished() == 0 && groupField("erpInFlight") == null);
    }

    private Map<String, Object> openCase() {
        return jdbc.sql("""
                SELECT id, version, strategy_applied, sf_values ->> 'street' AS sf, erp_values ->> 'street' AS erp
                  FROM sync.conflict_case WHERE status = 'OPEN'""").query().singleRow();
    }

    @Test
    void concurrentEditsOpenCaseAndWriteNothing() { // TS-120, FC-20, FR-12 AC1
        bothEditsArrive(true);

        assertThat(openCase()).containsEntry("sf", "7 Dock Street").containsEntry("erp", "22 Canal Lane")
                .containsEntry("strategy_applied", "LAST_WRITER_WINS");
        sf.verify(0, patchRequestedFor(urlEqualTo(COMPOSITE)));
        // the command sent before the ERP edit was seen carried If-Match "3", so the ERP refused it
        erp.verify(putRequestedFor(urlEqualTo(ADDRESS_PUT)).withHeader("If-Match", equalTo("\"3\"")));
        assertThat(groupField("baseHash")).isEqualTo(GroupHash.ofAddress(A));
        assertThat(groupField("pending")).isEqualTo("{}");
    }

    @Test
    void concurrentEditsArrivingErpFirstWithdrawTheQueuedSalesforceWrite() { // TS-120, FC-20 (other order)
        bothEditsArrive(false);

        assertThat(openCase()).containsEntry("sf", "7 Dock Street").containsEntry("erp", "22 Canal Lane");
        sf.verify(0, patchRequestedFor(urlEqualTo(COMPOSITE)));
        erp.verify(0, putRequestedFor(urlEqualTo(ADDRESS_PUT)));
        assertThat(jdbc.sql("SELECT count(*) FROM sfwriter.sf_write_request").query(Long.class).single())
                .as("the ERP value's write was withdrawn before a writer claimed it").isZero();
    }

    @Test
    void operatorTakesErpAndOnlySalesforceIsWrittenOnce() { // FR-13, UC-09, API-23
        bothEditsArrive(true);
        Map<String, Object> c = openCase();
        UUID id = (UUID) c.get("id");

        ConflictCase resolved = resolutions.resolve(id, (Long) c.get("version"), ConflictCase.Choice.TAKE_ERP, null,
                "Customer phoned the warehouse with the new address", OPERATOR);

        assertThat(resolved.status()).isEqualTo(ConflictCase.Status.RESOLVED);
        assertThat(resolved.resolvedValues()).containsEntry("street", "22 Canal Lane");
        pumpUntil(() -> groupField("pending").equals("{}"));
        sf.verify(1, patchRequestedFor(urlEqualTo(COMPOSITE))
                .withRequestBody(matchingJsonPath("$.records[0].ShippingStreet", equalTo("22 Canal Lane"))));
        erp.verify(1, putRequestedFor(urlEqualTo(ADDRESS_PUT))); // only the refused one from before
        assertThat(groupField("baseHash")).isEqualTo(GroupHash.ofAddress(C));
        assertThat(jdbc.sql("""
                SELECT count(*) FROM platform.audit_event WHERE action = 'CONFLICT_RESOLVED' AND target_id = :id""")
                .param("id", id.toString()).query(Long.class).single()).isEqualTo(1);

        assertThatThrownBy(() -> resolutions.resolve(id, resolved.version(), ConflictCase.Choice.TAKE_ERP, null,
                "Pressed the button a second time", OPERATOR))
                .isInstanceOfSatisfying(SyncBridgeException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.INVALID_STATE));
        sf.verify(1, patchRequestedFor(urlEqualTo(COMPOSITE)));
    }

    @Test
    void operatorTakesSalesforceSendsOneErpCommandWithTheCurrentVersion() { // FR-13, API-23
        bothEditsArrive(true);
        Map<String, Object> c = openCase();
        erpAnswersAddress(200, customer(B, 5));

        resolutions.resolve((UUID) c.get("id"), (Long) c.get("version"), ConflictCase.Choice.TAKE_SALESFORCE, null,
                "The sales user confirmed the dock address", OPERATOR);

        pumpUntil(() -> erpVersion() == 5 && groupField("erpInFlight") == null);
        erp.verify(1, putRequestedFor(urlEqualTo(ADDRESS_PUT)).withHeader("If-Match", equalTo("\"4\""))
                .withRequestBody(matchingJsonPath("$.street", equalTo("7 Dock Street"))));
        sf.verify(0, patchRequestedFor(urlEqualTo(COMPOSITE)));
        assertThat(groupField("baseHash")).isEqualTo(GroupHash.ofAddress(B));
        assertThat(openCases()).isZero();
    }

    @Test
    void aSalesforceEditTheHubsWriteOverwroteOpensACaseInsteadOfBeingLost() { // FC-50, UC-09 as seen on AWS
        // the ERP's change arrives first and the hub writes it to Salesforce, accepted 1.3 s after it ...
        clock.set(T.plusMillis(1300));
        salesforceAccepts();
        erpEdit(UUID.randomUUID(), T, 4, C, null);
        pumpUntil(() -> GroupHash.ofAddress(C).equals(groupField("baseHash")));
        sf.verify(1, patchRequestedFor(urlEqualTo(COMPOSITE)));

        // ... while a user's edit, committed 500 ms after the ERP's and before the hub's write, is seen only now
        long user = salesforceEdit("addr-race", T.plusMillis(500), "005J0000001PriyAAA", UI_ORIGIN, B);
        pumpUntil(() -> !inboxStatus(user).equals("RECEIVED"));

        assertThat(openCases()).as("concurrent edits: the operator decides").isEqualTo(1);
        assertThat(openCase()).containsEntry("sf", "7 Dock Street").containsEntry("erp", "22 Canal Lane");
        erp.verify(0, putRequestedFor(urlEqualTo(ADDRESS_PUT))); // Salesforce no longer holds the user's value

        // the echo of the hub's own write is not Salesforce agreeing with the ERP
        long echo = salesforceEdit("addr-race-echo", T.plusMillis(900), INTEGRATION_USER, HUB_ORIGIN, C);
        pumpUntil(() -> !inboxStatus(echo).equals("RECEIVED"));
        assertThat(openCases()).isEqualTo(1);

        // taking Salesforce's value writes it to the ERP and back to Salesforce, which holds the hub's write
        Map<String, Object> c = openCase();
        erpAnswersAddress(200, customer(B, 5));
        resolutions.resolve((UUID) c.get("id"), (Long) c.get("version"), ConflictCase.Choice.TAKE_SALESFORCE, null,
                "The sales user's edit was overwritten", OPERATOR);
        pumpUntil(() -> erpVersion() == 5 && groupField("erpInFlight") == null && "{}".equals(groupField("pending")));
        erp.verify(1, putRequestedFor(urlEqualTo(ADDRESS_PUT))
                .withRequestBody(matchingJsonPath("$.street", equalTo("7 Dock Street"))));
        sf.verify(1, patchRequestedFor(urlEqualTo(COMPOSITE))
                .withRequestBody(matchingJsonPath("$.records[0].ShippingStreet", equalTo("7 Dock Street"))));
        assertThat(groupField("baseHash")).isEqualTo(GroupHash.ofAddress(B));
    }

    @Test
    void staleOrIncompleteResolutionsAreRefused() { // RC-08, API-23 validation
        bothEditsArrive(true);
        Map<String, Object> c = openCase();
        UUID id = (UUID) c.get("id");
        long version = (Long) c.get("version");

        assertThatThrownBy(() -> resolutions.resolve(id, version + 1, ConflictCase.Choice.TAKE_ERP, null,
                "Decided on an older screen", OPERATOR))
                .isInstanceOfSatisfying(SyncBridgeException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.OPTIMISTIC_CONFLICT));
        assertThatThrownBy(() -> resolutions.resolve(id, version, ConflictCase.Choice.CUSTOM,
                Map.of("street", "5 Quay Road", "city", "Pune"), "Typed only part of the address", OPERATOR))
                .isInstanceOfSatisfying(SyncBridgeException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.VALIDATION_FAILED));
        assertThatThrownBy(() -> resolutions.resolve(id, version, ConflictCase.Choice.NO_ACTION, null,
                "Leave both values as they are", OPERATOR))
                .isInstanceOfSatisfying(SyncBridgeException.class,
                        e -> assertThat(e.code()).isEqualTo(ErrorCode.VALIDATION_FAILED));
        assertThat(openCases()).isEqualTo(1);
    }
}
