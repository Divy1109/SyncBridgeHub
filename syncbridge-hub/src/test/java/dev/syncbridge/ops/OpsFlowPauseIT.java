package dev.syncbridge.ops;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.patch;
import static com.github.tomakehurst.wiremock.client.WireMock.patchRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import dev.syncbridge.fixtures.AbstractWriterIT;
import dev.syncbridge.fixtures.OpsApi;
import dev.syncbridge.ops.adapter.security.RateLimits;
import java.net.http.HttpResponse;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;

/** UC-12 through the ops-api: pausing {@code sf-write} holds writes; resuming drains them in order. */
class OpsFlowPauseIT extends AbstractWriterIT {

    private static final String OPP_A = "006J000000NwTrAIAV";
    private static final String OPP_B = "006J000000NwTsBIAV";
    private static final String OPP_C = "006J000000NwTtCIAV";

    @LocalServerPort
    int port;

    @Autowired
    RateLimits rateLimits;

    OpsApi api;

    @BeforeEach
    void opsApi() {
        rateLimits.reset();
        api = new OpsApi(() -> port, clock);
    }

    @Test // TS-013 (UC-12, FR-33): writes accumulate while paused and drain in order on resume
    void pausedWritesAccumulateAndDrainInOrderOnResume() {
        assertThat(state("PAUSED").statusCode()).isEqualTo(200);
        long a = enqueue("Opportunity", OPP_A, Map.of("SB_Sync_Status__c", "SYNCED"), "a");
        long b = enqueue("Opportunity", OPP_B, Map.of("SB_Sync_Status__c", "FAILED"), "b");
        long c = enqueue("Opportunity", OPP_C, Map.of("SB_Sync_Status__c", "SYNCED"), "c");

        assertThat(writer.pollOnce()).isZero();
        assertThat(sf.getAllServeEvents()).as("nothing reaches Salesforce while paused").isEmpty();
        assertThat(api.read("/api/v1/status", "sb-viewer").path("flows").toString()).contains("PAUSED");
        assertThat(jdbc.sql("SELECT count(*) FROM sfwriter.sf_write_request WHERE status = 'PENDING'")
                .query(Long.class).single()).as("the backlog accumulates").isEqualTo(3);

        assertThat(state("RUNNING").statusCode()).isEqualTo(200);
        sf.stubFor(patch(urlEqualTo(COMPOSITE)).willReturn(aResponse().withStatus(200)
                .withHeader("Content-Type", "application/json").withBody("[{\"id\":\"%s\",\"success\":true,\"errors\":[]},"
                        .formatted(OPP_A) + "{\"id\":\"%s\",\"success\":true,\"errors\":[]},".formatted(OPP_B)
                        + "{\"id\":\"%s\",\"success\":true,\"errors\":[]}]".formatted(OPP_C))));
        assertThat(writer.pollOnce()).isEqualTo(3);

        sf.verify(1, patchRequestedFor(urlEqualTo(COMPOSITE))
                .withRequestBody(matchingJsonPath("$.records[0].id", equalTo(OPP_A)))
                .withRequestBody(matchingJsonPath("$.records[1].id", equalTo(OPP_B)))
                .withRequestBody(matchingJsonPath("$.records[2].id", equalTo(OPP_C))));
        assertThat(row(a)).containsEntry("status", "SUCCEEDED");
        assertThat(row(b)).containsEntry("status", "SUCCEEDED");
        assertThat(row(c)).containsEntry("status", "SUCCEEDED");
        assertThat(jdbc.sql("SELECT string_agg(action, ',' ORDER BY id) FROM platform.audit_event "
                + "WHERE actor_type = 'USER'").query(String.class).single()).isEqualTo("FLOW_PAUSED,FLOW_RESUMED");
    }

    private HttpResponse<String> state(String state) {
        long v = jdbc.sql("SELECT version FROM platform.flow_control WHERE flow_id = 'sf-write'").query(Long.class)
                .single();
        return api.send("PUT", "/api/v1/flows/sf-write/state", api.token("sb-operator"),
                "{\"state\":\"%s\",\"reason\":\"Salesforce release window 10:00-10:30\",\"expectedVersion\":%d}"
                        .formatted(state, v), OpsApi.actor(UUID.randomUUID().toString()));
    }
}
