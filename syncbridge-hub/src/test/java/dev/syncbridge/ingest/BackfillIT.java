package dev.syncbridge.ingest;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.stubbing.Scenario;
import dev.syncbridge.fixtures.AbstractInboxIT;
import dev.syncbridge.fixtures.Northwind;
import dev.syncbridge.fixtures.TestWireMock;
import dev.syncbridge.ingest.application.BackfillRuns;
import dev.syncbridge.ingest.application.BackfillWorker;
import dev.syncbridge.ingest.application.GapFetcher;
import dev.syncbridge.ingest.domain.BackfillRun;
import dev.syncbridge.messaging.api.InboxSource;
import dev.syncbridge.messaging.api.InboxStatus;
import dev.syncbridge.messaging.api.NewInboxEvent;
import dev.syncbridge.salesforce.domain.SalesforceSession;
import dev.syncbridge.platform.api.AuditActor;
import dev.syncbridge.salesforce.port.TokenMinter;
import dev.syncbridge.sync.api.SyncActions;
import dev.syncbridge.sync.api.SyncActions.Resync;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.TestPropertySource;

/** WF-09 paths besides TS-111: Bulk API 2.0, gap events, overflow and page failures (FR-04, docs/12 §2.3). */
@TestPropertySource(properties = {
        "syncbridge.backfill.enabled=true",
        "syncbridge.backfill.auto-start=false",
        "syncbridge.backfill.bulk-threshold=2",
        "syncbridge.backfill.page-size=1",
        "syncbridge.backfill.bulk-poll=10ms"})
@Import(BackfillIT.SalesforceTokens.class)
class BackfillIT extends AbstractInboxIT {

    private static final String DATA = "/services/data/v66.0";
    private static final Instant FROM = Instant.parse("2026-12-12T08:00:00Z");
    private static final Instant TO = Instant.parse("2026-12-12T09:00:00Z");
    private static final AuditActor OPERATOR = AuditActor.user("005J0000004OpRtIAK", "Ops Operator", "OPERATOR");

    @Autowired
    BackfillRuns runs;
    @Autowired
    BackfillWorker worker;
    @Autowired
    GapFetcher gaps;
    @Autowired
    SyncActions sync;
    private final WireMockServer sf = TestWireMock.server("salesforce");

    @BeforeEach
    void resetSalesforce() {
        TestWireMock.reset("salesforce");
    }

    private Map<String, Object> run() {
        return jdbc.sql("""
                SELECT status, method, bulk_job_id, records_found, records_enqueued, api_calls_used, error_code
                  FROM ingest.backfill_run""").query().singleRow();
    }

    private void drainInbox(long rows) {
        processor.start();
        await().atMost(Duration.ofSeconds(10)).until(() -> jdbc.sql("""
                SELECT count(*) FROM messaging.inbox_event WHERE status NOT IN ('RECEIVED', 'NEEDS_FETCH')""")
                .query(Long.class).single() == rows);
    }

    @Test
    void aWindowAboveTheThresholdIsReadByBulkApiInLocatorPages() { // WF-09 step 3, INT-03
        sf.stubFor(get(urlPathEqualTo(DATA + "/query")).withQueryParam("q", containing("COUNT()"))
                .willReturn(okJson("{\"totalSize\":3,\"done\":true,\"records\":[]}")));
        sf.stubFor(post(urlPathEqualTo(DATA + "/jobs/query")).willReturn(okJson("{\"id\":\"750J000000Bk01\"}")));
        sf.stubFor(get(urlPathEqualTo(DATA + "/jobs/query/750J000000Bk01")).inScenario("job")
                .whenScenarioStateIs(Scenario.STARTED).willReturn(okJson("{\"state\":\"InProgress\"}"))
                .willSetStateTo("done"));
        sf.stubFor(get(urlPathEqualTo(DATA + "/jobs/query/750J000000Bk01")).inScenario("job")
                .whenScenarioStateIs("done").willReturn(okJson("{\"state\":\"JobComplete\"}")));
        String header = "\"Id\",\"Name\",\"ShippingStreet\",\"ShippingCity\",\"ShippingStateCode\","
                + "\"ShippingPostalCode\",\"ShippingCountryCode\",\"SystemModstamp\",\"LastModifiedById\"\n";
        sf.stubFor(get(urlPathEqualTo(DATA + "/jobs/query/750J000000Bk01/results")).withQueryParam("locator",
                        com.github.tomakehurst.wiremock.client.WireMock.absent())
                .willReturn(aResponse().withHeader("Sforce-Locator", "MTAwMA").withBody(header
                        + "\"" + Northwind.ACCOUNT_NORTHWIND + "\",\"Northwind, \"\"Pune\"\"\",\"14 Harbour Road\","
                        + "\"Pune\",\"MH\",\"411001\",\"IN\",\"2026-12-12T08:10:00.000Z\",\"005J0000004AbCdIAK\"\n")));
        sf.stubFor(get(urlPathEqualTo(DATA + "/jobs/query/750J000000Bk01/results")).withQueryParam("locator",
                        equalTo("MTAwMA"))
                .willReturn(aResponse().withHeader("Sforce-Locator", "null").withBody(header
                        + "\"" + Northwind.ACCOUNT_CONTOSO + "\",\"Contoso Pumps\",\"\",\"\",\"\",\"\",\"\","
                        + "\"2026-12-12T08:20:00.000Z\",\"005J0000004AbCdIAK\"\n")));
        tx.executeWithoutResult(s -> runs.open(BackfillRun.Trigger.OPERATOR, "account", FROM, TO, "operator-1",
                "weekend outage recovery", UUID.randomUUID()));

        assertThat(worker.runOnce()).isTrue();

        assertThat(run()).containsEntry("status", "COMPLETED").containsEntry("method", "BULK_API_2")
                .containsEntry("bulk_job_id", "750J000000Bk01").containsEntry("records_found", 3)
                .containsEntry("records_enqueued", 2);
        sf.verify(postRequestedFor(urlPathEqualTo(DATA + "/jobs/query"))
                .withRequestBody(containing("FROM Account WHERE SystemModstamp >= 2026-12-12T08:00:00Z")));
        drainInbox(2);
        // the quoted comma and quotes survive the CSV; the empty address is not sent as one
        assertThat(jdbc.sql("""
                SELECT group_state #>> '{name,sf,hash}' IS NOT NULL AS has_name,
                       group_state -> 'shipping_address' IS NOT NULL AS has_address
                  FROM sync.sync_record WHERE sf_id = :id""").param("id", Northwind.ACCOUNT_CONTOSO).query()
                .singleRow()).containsEntry("has_name", true).containsEntry("has_address", false);
    }

    @Test
    void gapEventIsReplacedByAFetchedSnapshotAndOverflowOpensABackfill() { // docs/12 §2.3, FR-04
        sf.stubFor(get(urlPathEqualTo(DATA + "/query")).withQueryParam("q",
                        containing("WHERE Id = '" + Northwind.ACCOUNT_NORTHWIND + "'"))
                .willReturn(okJson("""
                        {"totalSize":1,"done":true,"records":[{"attributes":{"type":"Account"},
                         "Id":"%s","Name":"Northwind Traders Ltd","ShippingStreet":null,"ShippingCity":null,
                         "ShippingStateCode":null,"ShippingPostalCode":null,"ShippingCountryCode":null,
                         "SystemModstamp":"2026-12-12T08:30:00.000+0000","LastModifiedById":"005J0000004AbCdIAK"}]}"""
                        .formatted(Northwind.ACCOUNT_NORTHWIND))));
        long gap = storeRow(new NewInboxEvent(InboxSource.SF_CDC, "gap-1", "/data/AccountChangeEvent", null,
                "account", Northwind.ACCOUNT_NORTHWIND, "GAP_UPDATE", FROM, null, null, null, List.of(),
                "AccountChangeEvent-v1", "{}", UUID.randomUUID(), InboxStatus.NEEDS_FETCH, null, null));
        long overflow = storeRow(new NewInboxEvent(InboxSource.SF_CDC, "gap-2", "/data/AccountChangeEvent", null,
                "account", "*", "GAP_OVERFLOW", TO, null, null, null, List.of(), "AccountChangeEvent-v1", "{}",
                UUID.randomUUID(), InboxStatus.NEEDS_FETCH, null, null));

        assertThat(gaps.pollOnce()).isEqualTo(2);

        assertThat(status(gap)).isEqualTo("SKIPPED");
        assertThat(note(gap)).contains("fetched as SF_BACKFILL SNAPSHOT");
        assertThat(status(overflow)).isEqualTo("SKIPPED");
        // window [overflow commit − 5 min, now]
        assertThat(jdbc.sql("""
                SELECT trigger, status, window_start = :start AS from_commit FROM ingest.backfill_run""")
                .param("start", java.sql.Timestamp.from(TO.minus(Duration.ofMinutes(5)))).query().singleRow())
                .containsEntry("trigger", "GAP_EVENT").containsEntry("status", "PENDING")
                .containsEntry("from_commit", true);
        sf.verify(getRequestedFor(urlPathEqualTo(DATA + "/query")).withHeader("Sforce-Call-Options",
                equalTo("client=SyncBridge")));
        drainInbox(3);
        assertThat(jdbc.sql("SELECT status FROM messaging.inbox_event WHERE source = 'SF_BACKFILL'")
                .query(String.class).single()).isEqualTo("PROCESSED");
    }

    @Test // FC-53: a repeated API-07 resync of a record still waiting for its fetch costs one Salesforce read
    void aSecondResyncOfARecordStillWaitingForItsFetchJoinsTheFirstAndCostsOneRead() {
        stubNorthwindById();
        UUID record = seedNorthwindRecord();

        Resync first = tx.execute(s -> sync.resync(record, "SF_TO_ERP", "drift check", OPERATOR));
        Resync second = tx.execute(s -> sync.resync(record, "SF_TO_ERP", "drift check again", OPERATOR));

        assertThat(second.inboxEventId()).isEqualTo(first.inboxEventId());
        assertThat(second.status()).isEqualTo("NEEDS_FETCH");
        assertThat(resyncRows()).isEqualTo(1);
        assertThat(jdbc.sql("""
                SELECT count(*) FROM platform.audit_event
                 WHERE action = 'RECORD_RESYNC_REQUESTED' AND outcome = 'SUCCEEDED'""").query(Long.class).single())
                .as("each request is audited").isEqualTo(2);
        assertThat(gaps.pollOnce()).isEqualTo(1);
        sf.verify(1, getRequestedFor(urlPathEqualTo(DATA + "/query")));
        assertThat(status(first.inboxEventId())).isEqualTo("SKIPPED");
    }

    @Test // FC-53: a resync requested while the record's fetch is in flight is not merged into it
    void aResyncRequestedWhileTheFetchIsInFlightQueuesItsOwnRead() {
        UUID record = seedNorthwindRecord();
        Resync first = tx.execute(s -> sync.resync(record, "SF_TO_ERP", "drift check", OPERATOR));
        // the fetcher has claimed the row: its read may already predate the next request
        jdbc.sql("""
                UPDATE messaging.inbox_event SET claimed_by = 'fetcher-1', lease_until = now() + interval '30 seconds'
                 WHERE id = :id""").param("id", first.inboxEventId()).update();

        Resync second = tx.execute(s -> sync.resync(record, "SF_TO_ERP", "drift check again", OPERATOR));

        assertThat(second.inboxEventId()).isNotEqualTo(first.inboxEventId());
        assertThat(resyncRows()).isEqualTo(2);
    }

    private void stubNorthwindById() {
        sf.stubFor(get(urlPathEqualTo(DATA + "/query")).withQueryParam("q",
                        containing("WHERE Id = '" + Northwind.ACCOUNT_NORTHWIND + "'"))
                .willReturn(okJson("""
                        {"totalSize":1,"done":true,"records":[{"attributes":{"type":"Account"},
                         "Id":"%s","Name":"Northwind Traders Ltd","ShippingStreet":null,"ShippingCity":null,
                         "ShippingStateCode":null,"ShippingPostalCode":null,"ShippingCountryCode":null,
                         "SystemModstamp":"2026-12-12T08:30:00.000+0000","LastModifiedById":"005J0000004AbCdIAK"}]}"""
                        .formatted(Northwind.ACCOUNT_NORTHWIND))));
    }

    private UUID seedNorthwindRecord() {
        UUID id = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO sync.sync_record (id, entity, sf_id, erp_id, status, group_state, version)
                VALUES (:id, 'account', :sf, 'C-000045', 'ACTIVE', '{}'::jsonb, 1)""")
                .param("id", id).param("sf", Northwind.ACCOUNT_NORTHWIND).update();
        return id;
    }

    private long resyncRows() {
        return jdbc.sql("SELECT count(*) FROM messaging.inbox_event WHERE event_type = 'RESYNC'").query(Long.class)
                .single();
    }

    @Test
    void aPageThatKeepsFailingFailsTheRunWithItsErrorCode() { // WF-09 errors and retries
        sf.stubFor(get(urlPathEqualTo(DATA + "/query")).willReturn(aResponse().withStatus(503)));
        tx.executeWithoutResult(s -> runs.open(BackfillRun.Trigger.OPERATOR, "opportunity", FROM, TO,
                "operator-1", "weekend outage recovery", UUID.randomUUID()));

        assertThat(worker.runOnce()).isTrue();

        assertThat(run()).containsEntry("status", "FAILED").containsEntry("error_code", "SF_5XX")
                .containsEntry("api_calls_used", 3);
        sf.verify(3, getRequestedFor(urlPathEqualTo(DATA + "/query")));
    }

    @Test
    void oneActiveRunPerEntity() { // INV-07
        BackfillRun first = tx.execute(s -> runs.open(BackfillRun.Trigger.INVALID_REPLAY_ID, "account", FROM, TO,
                "system", null, UUID.randomUUID()));
        BackfillRun second = tx.execute(s -> runs.open(BackfillRun.Trigger.GAP_EVENT, "account", FROM, TO,
                "system", null, UUID.randomUUID()));

        assertThat(second.id()).isEqualTo(first.id());
        assertThat(jdbc.sql("SELECT count(*) FROM ingest.backfill_run").query(Long.class).single()).isEqualTo(1);
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class SalesforceTokens {

        @Bean
        @Primary
        TokenMinter fakeTokenMinter() {
            return () -> new SalesforceSession("test-access-token", TestWireMock.baseUrl("salesforce"),
                    "00DJ0000000SyncAAA", Instant.now());
        }
    }
}
