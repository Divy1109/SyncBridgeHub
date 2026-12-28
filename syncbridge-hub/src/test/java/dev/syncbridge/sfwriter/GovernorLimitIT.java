package dev.syncbridge.sfwriter;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.patch;
import static com.github.tomakehurst.wiremock.client.WireMock.patchRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.stubbing.Scenario.STARTED;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.github.tomakehurst.wiremock.client.WireMock;
import dev.syncbridge.fixtures.AbstractWriterIT;
import dev.syncbridge.fixtures.CompositeEcho;
import dev.syncbridge.fixtures.TestMeters;
import dev.syncbridge.platform.domain.ErrorCode;
import dev.syncbridge.platform.domain.SyncBridgeException;
import dev.syncbridge.salesforce.adapter.governor.GovernorRefresher;
import dev.syncbridge.salesforce.domain.Lane;
import dev.syncbridge.salesforce.port.ApiGovernor;
import dev.syncbridge.sfwriter.port.WriteLane;
import io.micrometer.core.instrument.MeterRegistry;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

/** ADR-0011 governor against ENT-09: states, lanes, limit pause and refill, with the writer in front of it. */
@TestPropertySource(properties = {
        "syncbridge.governor.refresh.enabled=true",
        "syncbridge.governor.refresh.auto-start=false",
        "syncbridge.governor.acquire-wait=0s"})
class GovernorLimitIT extends AbstractWriterIT {

    static final String LIMITS = "/services/data/v66.0/limits";
    static final String OPP_LIVE = "006J000000NwTrAIAV";
    static final String OPP_BACKFILL = "006J000000NwTsBIAV";

    @Autowired
    GovernorRefresher refresher;
    @Autowired
    ApiGovernor governor;
    @Autowired
    MeterRegistry meters;

    @BeforeEach
    void meters() {
        TestMeters.attach(meters);
    }

    private void orgUsed(int used, int max) {
        sf.stubFor(get(urlEqualTo(LIMITS)).willReturn(WireMock.okJson(
                "{\"DailyApiRequests\":{\"Max\":" + max + ",\"Remaining\":" + (max - used) + "}}")));
        assertThat(refresher.refreshOnce()).isPresent();
    }

    private String state() {
        return jdbc.sql("SELECT state FROM salesforce.api_budget WHERE lane = 'GLOBAL'").query(String.class).single();
    }

    private void echoComposite() {
        sf.stubFor(patch(urlEqualTo(COMPOSITE)).willReturn(aResponse().withTransformers(CompositeEcho.NAME)));
    }

    private void writes() {
        enqueue("Opportunity", OPP_LIVE, Map.of("SB_Sync_Status__c", "SYNCED"), "live", WriteLane.LIVE);
        enqueue("Opportunity", OPP_BACKFILL, Map.of("SB_Sync_Status__c", "SYNCED"), "backfill", WriteLane.BACKFILL);
    }

    private List<String> sentIds() {
        return sf.findAll(patchRequestedFor(urlEqualTo(COMPOSITE))).stream()
                .map(r -> r.getBodyAsString().contains(OPP_LIVE) ? "live" : "backfill").toList();
    }

    private String status(String ref) {
        return jdbc.sql("""
                SELECT status || ':' || attempts FROM sfwriter.sf_write_request
                 WHERE origins @> CAST(:o AS jsonb)""").param("o", "[{\"ref\":\"" + ref + "\"}]")
                .query(String.class).single();
    }

    @Test
    void limitErrorPausesAndLiveResumesFirst() { // TS-115, FC-15, FR-26, UC-14
        sf.stubFor(patch(urlEqualTo(COMPOSITE)).inScenario("limit").whenScenarioStateIs(STARTED)
                .willReturn(aResponse().withStatus(403).withHeader("Content-Type", "application/json")
                        .withBody("[{\"errorCode\":\"REQUEST_LIMIT_EXCEEDED\",\"message\":\"TotalRequests Limit exceeded.\"}]"))
                .willSetStateTo("recovered"));
        sf.stubFor(patch(urlEqualTo(COMPOSITE)).inScenario("limit").whenScenarioStateIs("recovered")
                .willReturn(aResponse().withTransformers(CompositeEcho.NAME)));
        writes();

        assertThat(writer.pollOnce()).as("the LIVE batch was refused and deferred").isZero();

        assertThat(state()).isEqualTo("LIMIT_PAUSED");
        assertThat(jdbc.sql("""
                SELECT paused_until BETWEEN now() + interval '14 minutes 50 seconds' AND now() + interval '15 minutes'
                  FROM salesforce.api_budget WHERE lane = 'GLOBAL'""").query(Boolean.class).single()).isTrue();
        assertThat(status("live")).as("no attempt spent").isEqualTo("PENDING:0");
        assertThat(TestMeters.gauge(meters, "syncbridge.governor.limit.paused")).isEqualTo(1);
        jdbc.sql("UPDATE sfwriter.sf_write_request SET next_attempt_at = now()").update();
        assertThat(writer.pollOnce()).as("paused: nothing is claimed").isZero();
        assertThatThrownBy(() -> refresher.refreshOnce()).as("not even a usage probe")
                .isInstanceOf(SyncBridgeException.class).extracting("code").isEqualTo(ErrorCode.GOVERNOR_NO_TOKEN);

        // the clock of the pause is the database's: end it as 15 minutes passing would
        jdbc.sql("UPDATE salesforce.api_budget SET paused_until = now() - interval '1 second' WHERE lane = 'GLOBAL'")
                .update();
        assertThat(writer.pollOnce()).isEqualTo(1);
        assertThat(writer.pollOnce()).as("BACKFILL waits while LIVE probes").isZero();

        assertThat(sentIds()).containsExactly("live", "live");
        assertThat(state()).isEqualTo("LIVE_ONLY");
        assertThat(status("live")).isEqualTo("SUCCEEDED:0");
        assertThat(status("backfill")).isEqualTo("PENDING:0");

        orgUsed(1_000, 100_000);
        assertThat(state()).isEqualTo("NORMAL");
        assertThat(writer.pollOnce()).isEqualTo(1);
        assertThat(sentIds()).containsExactly("live", "live", "backfill");
        assertThat(jdbc.sql("""
                SELECT string_agg(after->>'state', ',' ORDER BY id) FROM platform.audit_event
                 WHERE action = 'GOVERNOR_STATE_CHANGED'""").query(String.class).single())
                .isEqualTo("LIMIT_PAUSED,LIVE_ONLY,NORMAL");
    }

    @Test
    void usageAtEightyFivePercentOfTheShareStopsBackfillOnly() { // FR-26 AC1, docs/13 §4.4
        echoComposite();
        orgUsed(42_500, 100_000); // 85% of a 50% share
        writes();

        assertThat(state()).isEqualTo("LIVE_ONLY");
        assertThat(writer.pollOnce()).isEqualTo(1);
        assertThat(writer.pollOnce()).isZero();
        assertThat(sentIds()).containsExactly("live");
        assertThat(jdbc.sql("SELECT refill_per_second FROM salesforce.api_budget WHERE lane = 'LIVE'")
                .query(BigDecimal.class).single()).as("(50,000 − 42,500) / 86,400 × 60%")
                .isEqualByComparingTo("0.052083");
        assertThat(TestMeters.gauge(meters, "syncbridge.governor.remaining.share.percent")).isEqualTo(15);

        orgUsed(48_750, 100_000); // 2.5% of the share left
        assertThat(state()).isEqualTo("WRITES_PAUSED");
        enqueue("Opportunity", OPP_LIVE, Map.of("SB_Sync_Status__c", "NEEDS_ATTENTION"), "live-2", WriteLane.LIVE);
        assertThat(writer.pollOnce()).as("below 5%% even LIVE waits").isZero();

        orgUsed(40_000, 100_000); // 20% left: out of the pause, not yet past the 25% hysteresis
        assertThat(state()).isEqualTo("LIVE_ONLY");
        orgUsed(30_000, 100_000);
        assertThat(state()).isEqualTo("NORMAL");
        assertThat(writer.pollOnce()).isEqualTo(1);
        assertThat(writer.pollOnce()).isEqualTo(1);
        assertThat(sentIds()).containsExactly("live", "live", "backfill");
    }

    @Test
    void anEmptyLaneLeavesItsWritesQueuedWithoutSpendingAttempts() { // TX-10, FC-37
        echoComposite();
        jdbc.sql("UPDATE salesforce.api_budget SET tokens = 0.5, refill_per_second = 0 WHERE lane = 'BACKFILL'")
                .update();
        enqueue("Opportunity", OPP_BACKFILL, Map.of("SB_Sync_Status__c", "SYNCED"), "backfill", WriteLane.BACKFILL);

        assertThat(governor.openLanes()).as("less than one token closes the lane").doesNotContain(Lane.BACKFILL)
                .contains(Lane.LIVE, Lane.REPAIR);
        assertThat(writer.pollOnce()).isZero();

        assertThat(status("backfill")).as("not claimed, so not deferred either").isEqualTo("PENDING:0");
        assertThat(jdbc.sql("SELECT sf_error_code IS NULL AND next_attempt_at <= now() FROM sfwriter.sf_write_request")
                .query(Boolean.class).single()).isTrue();
        assertThat(sentIds()).isEmpty();
        governor.acquire(Lane.LIVE, 1); // other lanes are untouched
    }

    @Test
    void aStarvedLaneSendsItsQueuedWritesInOneCallWhenATokenArrives() { // FC-37 (NT-02/NT-03 found it)
        echoComposite();
        jdbc.sql("UPDATE salesforce.api_budget SET tokens = 0, refill_per_second = 0 WHERE lane = 'LIVE'").update();
        for (int n = 0; n < 5; n++) {
            enqueue("Opportunity", "006J00000StV%04dAV".formatted(n), Map.of("SB_Sync_Status__c", "SYNCED"),
                    "starved-" + n, WriteLane.LIVE);
            assertThat(writer.pollOnce()).as("an empty lane claims nothing").isZero();
        }
        assertThat(sf.findAll(patchRequestedFor(urlEqualTo(COMPOSITE)))).isEmpty();

        jdbc.sql("UPDATE salesforce.api_budget SET tokens = 1, updated_at = now() WHERE lane = 'LIVE'").update();

        assertThat(writer.pollOnce()).as("the one token carries every queued write").isEqualTo(5);
        assertThat(sf.findAll(patchRequestedFor(urlEqualTo(COMPOSITE)))).singleElement()
                .satisfies(r -> assertThat(r.getBodyAsString()).contains("StV0000", "StV0004"));
        assertThat(jdbc.sql("SELECT tokens::float8 FROM salesforce.api_budget WHERE lane = 'LIVE'")
                .query(Double.class).single()).isLessThan(1.0);
    }

    @Test
    void tokensRefillByDatabaseTimeUpToCapacity() { // ADR-0011 §2, TX-10
        jdbc.sql("""
                UPDATE salesforce.api_budget SET tokens = 0, refill_per_second = 0.5,
                       updated_at = now() - interval '10 seconds' WHERE lane = 'REPAIR'""").update();

        governor.acquire(Lane.REPAIR, 3);

        assertThat(jdbc.sql("SELECT tokens FROM salesforce.api_budget WHERE lane = 'REPAIR'").query(BigDecimal.class)
                .single()).isBetween(new BigDecimal("2.0"), new BigDecimal("2.1"));
        assertThatThrownBy(() -> governor.acquire(Lane.REPAIR, 3)).isInstanceOf(SyncBridgeException.class)
                .hasMessageContaining("REPAIR has");
        jdbc.sql("UPDATE salesforce.api_budget SET updated_at = now() - interval '1 day' WHERE lane = 'REPAIR'")
                .update();
        governor.acquire(Lane.REPAIR, 1);
        assertThat(jdbc.sql("SELECT tokens FROM salesforce.api_budget WHERE lane = 'REPAIR'").query(BigDecimal.class)
                .single()).as("capped at capacity before taking").isEqualByComparingTo("99");
    }
}
