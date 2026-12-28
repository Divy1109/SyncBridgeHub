package dev.syncbridge.ingest;

import static com.github.tomakehurst.wiremock.client.WireMock.containing;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.okJson;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.github.tomakehurst.wiremock.WireMockServer;
import dev.syncbridge.fixtures.AbstractListenerIT;
import dev.syncbridge.fixtures.FakePubSub;
import dev.syncbridge.fixtures.Northwind;
import dev.syncbridge.fixtures.TestWireMock;
import dev.syncbridge.ingest.application.BackfillWorker;
import dev.syncbridge.salesforce.domain.SalesforceSession;
import dev.syncbridge.salesforce.port.TokenMinter;
import dev.syncbridge.sync.application.InboxProcessor;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.TestPropertySource;

/**
 * FC-11: the stored replay ID is outside retention. The listener opens a backfill over
 * {@code [last commit − 5 min, now]} and resubscribes from LATEST; the backfill reads the window by REST query
 * (WireMock) and its snapshots converge the records through the normal inbox path (UC-10, FR-04).
 */
@TestPropertySource(properties = {
        "syncbridge.backfill.enabled=true",
        "syncbridge.backfill.auto-start=false",
        "syncbridge.inbox.enabled=true",
        "syncbridge.inbox.auto-start=false"})
@Import(ReplayExpiryIT.SalesforceTokens.class)
class ReplayExpiryIT extends AbstractListenerIT {

    private static final String QUERY = "/services/data/v66.0/query";
    private static final Instant LAST_COMMIT = Instant.parse("2026-12-12T08:00:00Z");

    @Autowired
    BackfillWorker backfill;
    @Autowired
    InboxProcessor processor;
    private final WireMockServer sf = TestWireMock.server("salesforce");

    @BeforeEach
    void salesforceAnswersTheWindow() {
        TestWireMock.reset("salesforce");
        sf.stubFor(get(urlPathEqualTo(QUERY)).withQueryParam("q", containing("SELECT COUNT() FROM Account"))
                .willReturn(okJson("{\"totalSize\":2,\"done\":true,\"records\":[]}")));
        sf.stubFor(get(urlPathEqualTo(QUERY)).withQueryParam("q", containing("SELECT Id, Name, Shipping"))
                .willReturn(okJson("""
                        {"totalSize":2,"done":false,"nextRecordsUrl":"/services/data/v66.0/query/01gJ000000Bf01-1",
                         "records":[%s]}""".formatted(account(Northwind.ACCOUNT_NORTHWIND, "Northwind Traders Ltd",
                        "2026-12-12T08:30:00.000+0000")))));
        sf.stubFor(get(urlPathEqualTo(QUERY + "/01gJ000000Bf01-1")).willReturn(okJson("""
                {"totalSize":2,"done":true,"records":[%s]}""".formatted(account(Northwind.ACCOUNT_CONTOSO,
                "Contoso Pumps", "2026-12-12T09:10:00.000+0000")))));
    }

    private static String account(String id, String name, String modstamp) {
        return """
                {"attributes":{"type":"Account"},"Id":"%s","Name":"%s","ShippingStreet":"14 Harbour Road",
                 "ShippingCity":"Pune","ShippingStateCode":"MH","ShippingPostalCode":"411001",
                 "ShippingCountryCode":"IN","SystemModstamp":"%s","LastModifiedById":"005J0000004AbCdIAK"}"""
                .formatted(id, name, modstamp);
    }

    private Map<String, Object> run() {
        return jdbc.sql("""
                SELECT trigger, entity, status, method, window_start, records_found, records_enqueued,
                       api_calls_used FROM ingest.backfill_run""").query().singleRow();
    }

    @Test
    void invalidReplayIdTriggersBackfillAndConverges() { // TS-111, FC-11, FR-04, UC-10
        jdbc.sql("""
                INSERT INTO ingest.listener_checkpoint (channel, replay_id, last_event_id, last_event_commit_ts,
                                                        leader_epoch, updated_by)
                VALUES (:c, :r, 'evt-old', :ts, 0, 'old-instance')""")
                .param("c", FakePubSub.ACCOUNT_CHANNEL).param("r", FakePubSub.replayId(2001))
                .param("ts", java.sql.Timestamp.from(LAST_COMMIT)).update();
        fake.retainFrom(2003);

        listener.start();

        await().atMost(Duration.ofSeconds(10)).until(() -> jdbc.sql(
                "SELECT count(*) FROM ingest.backfill_run").query(Long.class).single() == 1);
        assertThat(run()).containsEntry("trigger", "INVALID_REPLAY_ID").containsEntry("entity", "account")
                .containsEntry("status", "PENDING");
        assertThat(((java.sql.Timestamp) run().get("window_start")).toInstant())
                .as("last good commit − 5 min").isEqualTo(LAST_COMMIT.minus(Duration.ofMinutes(5)));
        await().atMost(Duration.ofSeconds(10)).until(() -> fake.subscribeCalls() >= 2 && fake.openStreams() >= 1);

        assertThat(backfill.runOnce()).isTrue();

        assertThat(run()).containsEntry("status", "COMPLETED").containsEntry("method", "REST_QUERY")
                .containsEntry("records_found", 2).containsEntry("records_enqueued", 2)
                .containsEntry("api_calls_used", 3);
        await().atMost(Duration.ofSeconds(10)).until(() -> {
            processor.pollOnce("test-inbox");
            return jdbc.sql("SELECT count(*) FROM messaging.inbox_event WHERE source = 'SF_BACKFILL'"
                    + " AND status = 'PROCESSED'").query(Long.class).single() == 2;
        });
        assertThat(jdbc.sql("""
                SELECT sf_id, sf_version FROM sync.sync_record WHERE entity = 'account' ORDER BY sf_id""")
                .query().listOfRows()).extracting(r -> r.get("sf_id"))
                .containsExactly(Northwind.ACCOUNT_CONTOSO, Northwind.ACCOUNT_NORTHWIND);
        sf.verify(getRequestedFor(urlPathEqualTo(QUERY)).withHeader("Sforce-Call-Options",
                com.github.tomakehurst.wiremock.client.WireMock.equalTo("client=SyncBridge")));

        // the worker dies after its last page: the run is taken again when its lease runs out and the repeat
        // stores nothing new (event IDs carry the run, the record and SystemModstamp; WF-09 idempotency)
        jdbc.sql("""
                UPDATE ingest.backfill_run SET status = 'RUNNING', claimed_by = 'dead-worker',
                       lease_until = now() - interval '1 second', completed_at = NULL""").update();
        assertThat(backfill.runOnce()).isTrue();
        assertThat(run()).containsEntry("status", "COMPLETED").containsEntry("records_enqueued", 2);
        assertThat(jdbc.sql("SELECT count(*) FROM messaging.inbox_event WHERE source = 'SF_BACKFILL'")
                .query(Long.class).single()).isEqualTo(2);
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
