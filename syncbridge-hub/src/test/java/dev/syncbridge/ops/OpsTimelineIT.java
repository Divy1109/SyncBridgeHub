package dev.syncbridge.ops;

import static org.assertj.core.api.Assertions.assertThat;

import dev.syncbridge.fixtures.AbstractErpFailureIT;
import dev.syncbridge.fixtures.FakeErp.Fault;
import dev.syncbridge.fixtures.FakeErp.Kind;
import dev.syncbridge.fixtures.Northwind;
import dev.syncbridge.fixtures.OpsApi;
import dev.syncbridge.ops.adapter.security.RateLimits;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.JsonNode;

/**
 * UC-15 worked example through the real order path: the order event delivered three times, the ERP's reply to
 * CreateSalesOrder lost after it committed, the retry answered from the ERP's stored result. Then the trace (API-33)
 * and the record timeline (API-36) tell that story.
 */
class OpsTimelineIT extends AbstractErpFailureIT {

    @LocalServerPort
    int port;

    @Autowired
    RateLimits rateLimits;

    OpsApi api;
    UUID recordId;

    @BeforeEach
    void runTheWorkedExample() {
        rateLimits.reset();
        api = new OpsApi(() -> port, clock);
        fakeErp.fault(Fault.of("POST", "/erp/v1/orders", Kind.COMMIT_THEN_DROP, 1));
        storeOrderEvent("pe-worked", Northwind.WORKED_SNAPSHOT_JSON);
        storeOrderEvent("pe-worked", Northwind.WORKED_SNAPSHOT_JSON); // delivered again (redelivery after a reconnect)
        storeOrderEvent("pe-worked", Northwind.WORKED_SNAPSHOT_JSON); // and once more
        pumpUntil(() -> sagaStatus().equals("COMPLETED"));
        String erpOrder = jdbc.sql("SELECT context ->> 'erpOrderId' FROM saga.saga_instance").query(String.class).single();
        // the Opportunity's CDC event links its sync record to the ERP order (OpportunityChangeHandler, S4)
        recordId = UUID.randomUUID();
        jdbc.sql("""
                INSERT INTO sync.sync_record (id, entity, sf_id, erp_id, status, group_state, last_synced_at,
                       last_correlation_id)
                VALUES (:id, 'opportunity', :sf, :erp, 'ACTIVE',
                        '{"erp_status": {"base": {"erp_order_id": "%s", "erp_order_status": "CONFIRMED"}}}',
                        now(), CAST(:c AS uuid))""".formatted(erpOrder))
                .param("id", recordId).param("sf", Northwind.OPPORTUNITY_WORKED).param("erp", erpOrder)
                .param("c", CORRELATION).update();
    }

    @Test // TS-014 (UC-15, FR-35): one correlation ID shows the order's whole path, oldest first
    void traceShowsTheWholeOrderPath() {
        JsonNode trace = api.read("/api/v1/traces/" + CORRELATION, "sb-viewer");

        List<String> kinds = trace.get("entries").valueStream().map(e -> e.get("kind").asString()).toList();
        assertThat(kinds.getFirst()).isEqualTo("INBOX_RECEIVED");
        assertThat(kinds).contains("SAGA_STARTED", "COMMAND_PUBLISHED", "SAGA_STEP", "SF_WRITE", "SAGA_FINISHED");
        assertThat(trace.get("truncated").asBoolean()).isFalse();
        List<String> at = trace.get("entries").valueStream().map(e -> e.get("at").asString()).toList();
        assertThat(at).isSortedAccordingTo(java.util.Comparator.comparing(java.time.Instant::parse));
        assertThat(trace.get("entries").valueStream().filter(e -> e.get("kind").asString().equals("SAGA_STEP"))
                .map(e -> e.get("summary").asString())).anyMatch(s -> s.startsWith("CREATE_ORDER"))
                .anyMatch(s -> s.startsWith("CONFIRM_ORDER"));
    }

    @Test // TS-027 (FR-43, UC-15): one order, the attempts, two blocked duplicates; masked for viewers
    void recordTimelineTellsTheStoryOfTheOrder() {
        JsonNode t = api.read("/api/v1/sync-records/" + recordId + "/timeline", "sb-viewer");

        assertThat(fakeErp.orders()).as("one order in the ERP").isEqualTo(1);
        JsonNode summary = t.get("summary");
        assertThat(summary.get("duplicatesBlocked").asLong()).isEqualTo(2);
        long stepAttempts = jdbc.sql("SELECT count(*) FROM saga.saga_step_log").query(Long.class).single();
        long writes = jdbc.sql("SELECT count(*) FROM sfwriter.sf_write_request").query(Long.class).single();
        assertThat(summary.get("attempts").asLong()).isEqualTo(stepAttempts + writes);
        assertThat(summary.get("conflicts").asLong()).isZero();
        assertThat(summary.get("correlationIds").valueStream().map(JsonNode::asString)).containsExactly(CORRELATION);
        assertThat(summary.get("currentState").asString()).isEqualTo("ACTIVE");
        assertThat(t.get("erpId").asString()).startsWith("SO-");

        List<String> kinds = t.get("entries").valueStream().map(e -> e.get("kind").asString()).toList();
        assertThat(kinds).contains("INBOX_RECEIVED", "DUPLICATE_BLOCKED", "SAGA_STEP", "SF_WRITE");
        assertThat(t.get("entries").valueStream().map(e -> e.get("system").asString()))
                .contains("SALESFORCE", "HUB", "ERP");
        assertThat(t.get("entries").valueStream().filter(e -> e.get("kind").asString().equals("FAILURE")))
                .as("the lost reply is on the record").isNotEmpty();

        JsonNode onlySteps = api.read("/api/v1/sync-records/" + recordId + "/timeline?kinds=SAGA_STEP&limit=2",
                "sb-operator");
        assertThat(onlySteps.get("entries")).hasSize(2);
        assertThat(onlySteps.get("truncated").asBoolean()).isTrue();
        assertThat(api.get("/api/v1/sync-records/" + recordId + "/timeline?limit=501", api.token("sb-viewer"))
                .statusCode()).isEqualTo(400);
    }
}
