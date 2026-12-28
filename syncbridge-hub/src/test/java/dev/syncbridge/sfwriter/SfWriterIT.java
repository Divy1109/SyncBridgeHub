package dev.syncbridge.sfwriter;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.patch;
import static com.github.tomakehurst.wiremock.client.WireMock.patchRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import dev.syncbridge.fixtures.AbstractWriterIT;
import dev.syncbridge.platform.api.AuditActor;
import dev.syncbridge.platform.domain.FlowId;
import dev.syncbridge.sfwriter.api.SfWriteOutcome;
import dev.syncbridge.sfwriter.application.SfWriteBatches;
import dev.syncbridge.sync.domain.CanonicalAddress;
import dev.syncbridge.sync.domain.GroupHash;
import dev.syncbridge.sync.domain.SyncRecord;
import dev.syncbridge.sync.port.SyncRecordRepository;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** WF-08 basic writer (T-3.7): Composite batching, coalescing, per-record results, retries, echo hashes. */
class SfWriterIT extends AbstractWriterIT {

    static final String OPP_A = "006J000000NwTrAIAV";
    static final String OPP_B = "006J000000NwTsBIAV";
    static final String ACCOUNT = "001J000000NwTrAIAQ";
    static final java.util.Set<dev.syncbridge.sfwriter.port.WriteLane> ALL_LANES =
            java.util.EnumSet.allOf(dev.syncbridge.sfwriter.port.WriteLane.class);

    @Autowired
    SyncRecordRepository records;
    @Autowired
    SfWriteBatches batches;
    @Autowired
    dev.syncbridge.platform.api.ClockPort clock;

    void salesforceAnswers(int status, String body) {
        sf.stubFor(patch(urlEqualTo(COMPOSITE)).willReturn(aResponse().withStatus(status)
                .withHeader("Content-Type", "application/json").withBody(body)));
    }

    @Test
    void coalescedWritesGoOutInOneCompositeCall() { // FR-25, FR-27, docs/12 §2.6
        long a = enqueue("Opportunity", OPP_A, Map.of("SB_Sync_Status__c", "PENDING"), "a1");
        long a2 = enqueue("Opportunity", OPP_A, Map.of("SB_Sync_Status__c", "SYNCED", "SB_ERP_Order_Id__c",
                "SO-000123"), "a2");
        long b = enqueue("Opportunity", OPP_B, Map.of("SB_Sync_Status__c", "FAILED"), "b1");
        salesforceAnswers(200, "[{\"id\":\"" + OPP_A + "\",\"success\":true,\"errors\":[]},"
                + "{\"id\":\"" + OPP_B + "\",\"success\":true,\"errors\":[]}]");

        assertThat(writer.pollOnce()).isEqualTo(2);

        assertThat(a2).as("the second request merged into the first").isEqualTo(a);
        sf.verify(1, patchRequestedFor(urlEqualTo(COMPOSITE))
                .withHeader("Sforce-Call-Options", equalTo("client=SyncBridge"))
                .withHeader("Authorization", equalTo("Bearer test-access-token"))
                .withRequestBody(equalToJson("""
                        {"allOrNone":false,"records":[
                          {"attributes":{"type":"Opportunity"},"id":"%s","SB_Sync_Status__c":"SYNCED",
                           "SB_ERP_Order_Id__c":"SO-000123"},
                          {"attributes":{"type":"Opportunity"},"id":"%s","SB_Sync_Status__c":"FAILED"}]}"""
                        .formatted(OPP_A, OPP_B))));
        assertThat(row(a)).containsEntry("status", "SUCCEEDED");
        assertThat(row(b)).containsEntry("status", "SUCCEEDED");
        assertThat(outcomes.all()).extracting(o -> o.origin().ref()).containsExactlyInAnyOrder("a1", "a2", "b1");
        assertThat(outcomes.all()).allSatisfy(o -> assertThat(o.status()).isEqualTo(SfWriteOutcome.Status.SUCCEEDED));
        assertThat(writer.pollOnce()).isZero();
    }

    @Test
    void aRecordErrorFailsOnlyThatRecordAndTellsItsOrigin() { // docs/12 §2.6 permanent (record)
        long a = enqueue("Opportunity", OPP_A, Map.of("SB_Sync_Status__c", "SYNCED"), "a");
        long b = enqueue("Opportunity", OPP_B, Map.of("SB_Sync_Status__c", "SYNCED"), "b");
        salesforceAnswers(200, "[{\"id\":\"" + OPP_A + "\",\"success\":true,\"errors\":[]},"
                + "{\"success\":false,\"errors\":[{\"statusCode\":\"FIELD_CUSTOM_VALIDATION_EXCEPTION\","
                + "\"message\":\"Stage is locked\"}]}]");

        writer.pollOnce();

        assertThat(row(a)).containsEntry("status", "SUCCEEDED");
        assertThat(row(b)).containsEntry("status", "FAILED")
                .containsEntry("sf_error_code", "FIELD_CUSTOM_VALIDATION_EXCEPTION");
        SfWriteOutcome failed = outcomes.all().stream().filter(o -> o.origin().ref().equals("b")).findFirst()
                .orElseThrow();
        assertThat(failed.status()).isEqualTo(SfWriteOutcome.Status.FAILED);
        assertThat(failed.errorMessage()).isEqualTo("Stage is locked");
    }

    @Test
    void aLockedRowIsRetriedLaterWithoutTellingTheOrigin() { // UNABLE_TO_LOCK_ROW, back-off 5 s → 5 min
        long a = enqueue("Opportunity", OPP_A, Map.of("SB_Sync_Status__c", "SYNCED"), "a");
        salesforceAnswers(200, "[{\"success\":false,\"errors\":[{\"statusCode\":\"UNABLE_TO_LOCK_ROW\","
                + "\"message\":\"locked\"}]}]");

        writer.pollOnce();

        assertThat(row(a)).containsEntry("status", "PENDING").containsEntry("attempts", 1)
                .containsEntry("sf_error_code", "UNABLE_TO_LOCK_ROW").containsEntry("later", true);
        assertThat(outcomes.all()).isEmpty();
        assertThat(writer.pollOnce()).as("not due yet").isZero();
    }

    @Test
    void anOutageReturnsTheWholeBatchToPending() { // HTTP 5xx: outcome unknown, resend is safe
        long a = enqueue("Opportunity", OPP_A, Map.of("SB_Sync_Status__c", "SYNCED"), "a");
        long b = enqueue("Opportunity", OPP_B, Map.of("SB_Sync_Status__c", "SYNCED"), "b");
        salesforceAnswers(503, "[{\"errorCode\":\"SERVER_UNAVAILABLE\"}]");

        writer.pollOnce();

        assertThat(row(a)).containsEntry("status", "PENDING").containsEntry("sf_error_code", "SF_5XX")
                .containsEntry("attempts", 1);
        assertThat(row(b)).containsEntry("status", "PENDING");
        assertThat(outcomes.all()).isEmpty();
    }

    @Test
    void writingAnAccountAddressStoresTheEchoHash() { // T-3.7 acceptance, docs/12 §2.5 step 2
        UUID id = UUID.randomUUID();
        tx.executeWithoutResult(s -> records.insert(SyncRecord.newFromSalesforce(id, "account", ACCOUNT)));
        Map<String, Object> address = new LinkedHashMap<>();
        address.put("ShippingStreet", "7 Dock Street");
        address.put("ShippingCity", "Mumbai");
        address.put("ShippingStateCode", "MH");
        address.put("ShippingPostalCode", "400001");
        address.put("ShippingCountryCode", "IN");
        enqueue("Account", ACCOUNT, address, "address");
        salesforceAnswers(200, "[{\"id\":\"" + ACCOUNT + "\",\"success\":true,\"errors\":[]}]");

        writer.pollOnce();

        SyncRecord r = tx.execute(s -> records.findBySfIdForUpdate("account", ACCOUNT).orElseThrow());
        assertThat(r.group("shipping_address").sf().hash()).isEqualTo(GroupHash.ofAddress(
                new CanonicalAddress("7 Dock Street", "Mumbai", "MH", "400001", "IN")));
        assertThat(r.groups()).doesNotContainKey("name");
    }

    @Test
    void aSuccessfulWriteRecordsWhenTheRecordWasLastSynced() { // FC-44, TX-07: the record page said "never"
        UUID id = UUID.randomUUID();
        tx.executeWithoutResult(s -> records.insert(SyncRecord.newFromSalesforce(id, "opportunity", OPP_A)));
        java.time.Instant before = clock.now();
        enqueue("Opportunity", OPP_A, Map.of("SB_Sync_Status__c", "SYNCED", "SB_ERP_Order_Id__c", "SO-000123"),
                "write-back");
        salesforceAnswers(200, "[{\"id\":\"" + OPP_A + "\",\"success\":true,\"errors\":[]}]");

        writer.pollOnce();

        SyncRecord r = tx.execute(s -> records.findBySfIdForUpdate("opportunity", OPP_A).orElseThrow());
        assertThat(r.lastSyncedAt()).isNotNull().isAfterOrEqualTo(before);
    }

    @Test
    void aFailedWriteLeavesTheLastSyncTimeAlone() { // FC-44: only a write Salesforce accepted counts
        UUID id = UUID.randomUUID();
        tx.executeWithoutResult(s -> records.insert(SyncRecord.newFromSalesforce(id, "opportunity", OPP_B)));
        enqueue("Opportunity", OPP_B, Map.of("SB_Sync_Status__c", "SYNCED"), "write-back");
        salesforceAnswers(200, "[{\"success\":false,\"errors\":[{\"statusCode\":\"FIELD_CUSTOM_VALIDATION_EXCEPTION\","
                + "\"message\":\"no\",\"fields\":[]}]}]");

        writer.pollOnce();

        SyncRecord r = tx.execute(s -> records.findBySfIdForUpdate("opportunity", OPP_B).orElseThrow());
        assertThat(r.lastSyncedAt()).isNull();
    }

    @Test
    void pausedSfWriteFlowSendsNothing() { // flow sf-write, FR-33
        flows.change(FlowId.SF_WRITE, false, "test pause", AuditActor.system("test"),
                flows.get(FlowId.SF_WRITE).version());
        long a = enqueue("Opportunity", OPP_A, Map.of("SB_Sync_Status__c", "SYNCED"), "a");

        assertThat(writer.pollOnce()).isZero();

        assertThat(row(a)).containsEntry("status", "PENDING");
        assertThat(sf.getAllServeEvents()).isEmpty();
    }

    @Test
    void aRecordInFlightIsNotSentAgainUntilItsBatchEnds() { // CR-05 per-record order
        enqueue("Opportunity", OPP_A, Map.of("SB_Sync_Status__c", "PENDING"), "first");
        var inFlight = tx.execute(s -> batches.claim(UUID.randomUUID(), "other-writer", ALL_LANES));
        long newer = enqueue("Opportunity", OPP_A, Map.of("SB_Sync_Status__c", "SYNCED"), "second");

        assertThat(inFlight).hasSize(1);
        assertThat(writer.pollOnce()).isZero();
        assertThat(row(newer)).containsEntry("status", "PENDING");
    }

    @Test
    void anExpiredLeaseIsMergedIntoTheNewerRequestAndSentOnce() { // writer crash after claim
        long first = enqueue("Opportunity", OPP_A, Map.of("SB_Sync_Status__c", "PENDING", "SB_Correlation_Id__c",
                CORRELATION.toString()), "first");
        tx.execute(s -> batches.claim(UUID.randomUUID(), "crashed-writer", ALL_LANES));
        long newer = enqueue("Opportunity", OPP_A, Map.of("SB_Sync_Status__c", "SYNCED"), "second");
        jdbc.sql("UPDATE sfwriter.sf_write_request SET lease_until = now() - interval '1 second' WHERE id = :id")
                .param("id", first).update();
        salesforceAnswers(200, "[{\"id\":\"" + OPP_A + "\",\"success\":true,\"errors\":[]}]");

        assertThat(writer.pollOnce()).isEqualTo(1);

        sf.verify(1, patchRequestedFor(urlEqualTo(COMPOSITE)).withRequestBody(equalToJson("""
                {"allOrNone":false,"records":[{"attributes":{"type":"Opportunity"},"id":"%s",
                 "SB_Sync_Status__c":"SYNCED","SB_Correlation_Id__c":"%s"}]}""".formatted(OPP_A, CORRELATION))));
        assertThat(jdbc.sql("SELECT count(*) FROM sfwriter.sf_write_request").query(Long.class).single()).isEqualTo(1);
        assertThat(row(newer)).containsEntry("status", "SUCCEEDED");
        assertThat(outcomes.all()).extracting(o -> o.origin().ref()).containsExactlyInAnyOrder("first", "second");
    }
}
