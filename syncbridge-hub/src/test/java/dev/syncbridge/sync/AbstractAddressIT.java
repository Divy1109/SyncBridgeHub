package dev.syncbridge.sync;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.patch;
import static com.github.tomakehurst.wiremock.client.WireMock.put;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;

import dev.syncbridge.erp.application.ErpEventIntake;
import dev.syncbridge.fixtures.AbstractOrderIT;
import dev.syncbridge.fixtures.Northwind;
import dev.syncbridge.messaging.api.InboxSource;
import dev.syncbridge.messaging.api.InboxStatus;
import dev.syncbridge.messaging.api.NewInboxEvent;
import dev.syncbridge.sync.domain.CanonicalAddress;
import dev.syncbridge.sync.domain.GroupHash;
import dev.syncbridge.sync.domain.GroupState;
import dev.syncbridge.sync.domain.SideState;
import dev.syncbridge.sync.domain.SyncRecord;
import dev.syncbridge.sync.domain.SyncStatus;
import dev.syncbridge.sync.port.SyncRecordRepository;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * T-5.2 address tests: Northwind's Account is linked to ERP customer {@code C-000045} at version 3 and both sides
 * hold address {@link #A}. Salesforce changes arrive as CDC rows, ERP changes through {@link ErpEventIntake} as the
 * QUE-03 poller would hand them over; ERP and Salesforce are WireMock.
 */
abstract class AbstractAddressIT extends AbstractOrderIT {

    static final String ACCOUNT = Northwind.ACCOUNT_NORTHWIND;
    static final String CUSTOMER = "C-000045";
    static final String INTEGRATION_USER = "005J0000009SyncAAA";
    static final String UI_ORIGIN = "com/salesforce/api/soap/66.0;client=SalesforceUI";
    static final String HUB_ORIGIN = "com/salesforce/api/rest/66.0;client=SyncBridge";
    static final String ADDRESS_PUT = "/erp/v1/customers/" + CUSTOMER + "/shipping-address";
    static final CanonicalAddress A = new CanonicalAddress("14 Harbour Road", "Pune", "MH", "411001", "IN");
    /** What a sales user types in Salesforce (the CDC fixture fixes state, postal code and country). */
    static final CanonicalAddress B = new CanonicalAddress("7 Dock Street", "Mumbai", "MH", "411001", "IN");
    /** What an ERP user types. */
    static final CanonicalAddress C = new CanonicalAddress("22 Canal Lane", "Nagpur", "MH", "411001", "IN");

    @Autowired
    SyncRecordRepository records;
    @Autowired
    ErpEventIntake erpEvents;

    @BeforeEach
    void linkedAccountWithAgreedAddress() {
        String hash = GroupHash.ofAddress(A);
        String ts = T.minusSeconds(3600).toString();
        GroupState agreed = new GroupState(hash, new SideState(hash, ts, ts, A.toValues()),
                new SideState(hash, ts, "3", A.toValues()), A.toValues(), null);
        tx.executeWithoutResult(s -> records.insert(new SyncRecord(UUID.randomUUID(), "account", ACCOUNT, CUSTOMER,
                SyncStatus.ACTIVE, Map.of("shipping_address", agreed), ts, 3L, 0, null, UUID.randomUUID())));
    }

    /** An Account CDC row changing the street and city. */
    long salesforceEdit(String eventId, Instant commitTs, String user, String origin, CanonicalAddress a) {
        String payload = """
                {"ChangeEventHeader":{"entityName":"Account","recordIds":["%s"],"changeType":"UPDATE",
                 "commitTimestamp":%d,"commitUser":"%s"},"ShippingAddress":{"Street":"%s","City":"%s",
                 "StateCode":"%s","PostalCode":"%s","CountryCode":"%s"}}""".formatted(ACCOUNT,
                commitTs.toEpochMilli(), user, a.street(), a.city(), a.state(), a.postalCode(), a.country());
        NewInboxEvent row = new NewInboxEvent(InboxSource.SF_CDC, eventId, "/data/AccountChangeEvent", null,
                "account", ACCOUNT, "UPDATE", commitTs, null, user, origin,
                List.of("ShippingAddress.Street", "ShippingAddress.City"), "AccountChangeEvent-v1", payload,
                UUID.randomUUID(), InboxStatus.RECEIVED, null, null);
        tx.executeWithoutResult(s -> inbox.store(List.of(row)));
        return inboxId("SF_CDC", eventId);
    }

    /** MSG-11 as the mock ERP emits it (docs/12 §4.2), handed to the intake as the QUE-03 poller would. */
    long erpEdit(UUID eventId, Instant occurredAt, long version, CanonicalAddress a, @Nullable UUID causedBy) {
        String caused = causedBy == null ? "null"
                : "{\"commandId\":\"" + causedBy + "\",\"origin\":\"SYNCBRIDGE\"}";
        String body = """
                {"messageId":"%1$s","eventId":"%1$s","type":"CustomerAddressChanged","schemaVersion":1,
                 "occurredAt":"%2$s","correlationId":"%3$s","aggregate":{"type":"customer","id":"%4$s"},
                 "payload":{"customerId":"%4$s","externalRef":"%5$s","address":{"street":"%6$s","city":"%7$s",
                 "state":"%8$s","postalCode":"%9$s","country":"%10$s"},"version":%11$d,"occurredAt":"%2$s",
                 "causedBy":%12$s}}""".formatted(eventId, occurredAt, UUID.randomUUID(), CUSTOMER, ACCOUNT,
                a.street(), a.city(), a.state(), a.postalCode(), a.country(), version, caused);
        erpEvents.accept(body, 1, "sqs-" + eventId);
        return inboxId("ERP_EVENT", eventId.toString());
    }

    long inboxId(String source, String eventId) {
        return jdbc.sql("SELECT id FROM messaging.inbox_event WHERE source = :s AND event_id = :e")
                .param("s", source).param("e", eventId).query(Long.class).single();
    }

    void erpAnswersAddress(int status, String body) {
        erp.stubFor(put(urlEqualTo(ADDRESS_PUT)).willReturn(aResponse().withStatus(status)
                .withHeader("Content-Type", status == 412 ? "application/problem+json" : "application/json")
                .withBody(body)));
    }

    static String customer(CanonicalAddress a, long version) {
        return """
                {"id":"%s","externalRef":"%s","name":"Northwind Traders","shippingAddress":{"street":"%s",
                 "city":"%s","state":"%s","postalCode":"%s","country":"%s"},"version":%d}""".formatted(CUSTOMER,
                ACCOUNT, a.street(), a.city(), a.state(), a.postalCode(), a.country(), version);
    }

    static String versionMismatch(CanonicalAddress current, long version) {
        return """
                {"type":"urn:mockerp:problem:version-mismatch","title":"Precondition Failed","status":412,
                 "code":"version-mismatch","detail":"Customer %s is at version %d","current":%s}"""
                .formatted(CUSTOMER, version, customer(current, version));
    }

    void salesforceAccepts() {
        sf.stubFor(patch(urlEqualTo(COMPOSITE)).willReturn(aResponse().withStatus(200)
                .withHeader("Content-Type", "application/json")
                .withBody("[{\"id\":\"" + ACCOUNT + "\",\"success\":true,\"errors\":[]}]")));
    }

    @Nullable String groupField(String jsonPath) {
        return jdbc.sql("SELECT group_state #>> CAST(:p AS text[]) FROM sync.sync_record WHERE sf_id = :id")
                .param("p", "{shipping_address," + jsonPath + "}").param("id", ACCOUNT)
                .query(String.class).optional().orElse(null);
    }

    long erpVersion() {
        return jdbc.sql("SELECT erp_version FROM sync.sync_record WHERE sf_id = :id").param("id", ACCOUNT)
                .query(Long.class).single();
    }

    long openCases() {
        return jdbc.sql("SELECT count(*) FROM sync.conflict_case WHERE status = 'OPEN'").query(Long.class).single();
    }
}
