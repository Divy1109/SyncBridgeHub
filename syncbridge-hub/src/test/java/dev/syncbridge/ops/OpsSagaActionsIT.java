package dev.syncbridge.ops;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.patch;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import dev.syncbridge.fixtures.AbstractErpFailureIT;
import dev.syncbridge.fixtures.CompositeEcho;
import dev.syncbridge.fixtures.DbFingerprint;
import dev.syncbridge.fixtures.FakeErp.Fault;
import dev.syncbridge.fixtures.FakeErp.Kind;
import dev.syncbridge.fixtures.Northwind;
import dev.syncbridge.fixtures.OpsApi;
import dev.syncbridge.ops.adapter.security.RateLimits;
import java.net.http.HttpResponse;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.JsonNode;

/** API-13 and API-14 over HTTP on real sagas against the fake ERP, with their dry runs (T-6.4). */
class OpsSagaActionsIT extends AbstractErpFailureIT {

    private static final String REASON = "\"reason\":\"ERP team fixed the outage at 10:05\"";

    /** The worked example with line 2 replaced by 10 × SKU-SEAL-005 (as in OrderCompensationIT). */
    private static final String SEAL_SNAPSHOT = Northwind.WORKED_SNAPSHOT_JSON
            .replace("\"amountMinor\":13220000", "\"amountMinor\":12680000")
            .replace("{\"lineNo\":2,\"productCode\":\"SKU-VALVE-020\",\"erpProductId\":\"P-000102\",\"quantity\":4,"
                    + "\"unitPriceMinor\":180000}", "{\"lineNo\":2,\"productCode\":\"SKU-SEAL-005\","
                    + "\"erpProductId\":\"P-000103\",\"quantity\":10,\"unitPriceMinor\":18000}");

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

    @Test // TS-028 (FR-44, FR-19): a stuck compensation's retry previews the replay, then resumes with the same commandId
    void retryOfAStuckStepPreviewsTheReplayThenResumes() {
        fakeErp.stock(Northwind.SKU_SEAL, 6);
        fakeErp.fault(Fault.of("POST", "/erp/v1/orders/[^/]+/cancellation", Kind.HTTP_500, -1));
        storeOrderEvent("pe-c2-stuck", SEAL_SNAPSHOT);
        pumpUntil(() -> latestStepStatus("CANCEL_ORDER").equals("FAILED_RETRYABLE"));
        expireDeadlines();
        sweeper.sweepOnce();
        assertThat(sagaStatus()).isEqualTo("NEEDS_ATTENTION");
        UUID sagaId = sagaId();
        String command = jdbc.sql("SELECT command_id::text FROM saga.saga_step_log WHERE step = 'CANCEL_ORDER'")
                .query(String.class).single();

        Map<String, String> before = DbFingerprint.take();
        JsonNode preview = dryRun("/api/v1/sagas/" + sagaId + "/retry", "{\"expectedVersion\":" + version() + "}");
        assertThat(DbFingerprint.take()).as("the dry run wrote nothing").isEqualTo(before);
        assertThat(preview.path("allowed").asBoolean()).isTrue();
        assertThat(preview.path("risk").asString()).isEqualTo("IDEMPOTENT_REPLAY");
        assertThat(preview.path("effects").toString()).contains("CancelSalesOrder").contains(command);

        fakeErp.clearFaults();
        HttpResponse<String> retry = operator("/api/v1/sagas/" + sagaId + "/retry",
                "{\"expectedVersion\":" + version() + "," + REASON + "}");
        assertThat(retry.statusCode()).as(retry.body()).isEqualTo(200);
        pumpUntil(() -> sagaStatus().equals("COMPENSATED"));
        assertThat(jdbc.sql("SELECT count(DISTINCT command_id) || ':' || count(*) FROM saga.saga_step_log "
                + "WHERE step = 'CANCEL_ORDER'").query(String.class).single()).isEqualTo("1:2");
        assertThat(audits("SAGA_STEP_RETRIED")).isEqualTo(1);

        HttpResponse<String> again = operator("/api/v1/sagas/" + sagaId + "/retry",
                "{\"expectedVersion\":" + version() + "," + REASON + "}");
        assertThat(again.statusCode()).as("a terminal saga").isEqualTo(409);
    }

    @Test // TS-028 (FR-44, FR-18): forced compensation before the pivot previews and then undoes completed steps
    void forcedCompensationBeforeThePivotUndoesCompletedSteps() {
        fakeErp.fault(Fault.of("POST", "/erp/v1/orders/[^/]+/reservations", Kind.HTTP_500, -1));
        storeOrderEvent("pe-force", Northwind.WORKED_SNAPSHOT_JSON);
        pumpUntil(() -> latestStepStatus("RESERVE_STOCK").equals("FAILED_RETRYABLE"));
        expireDeadlines();
        sweeper.sweepOnce();
        assertThat(sagaStatus()).isEqualTo("NEEDS_ATTENTION");
        UUID sagaId = sagaId();

        JsonNode preview = dryRun("/api/v1/sagas/" + sagaId + "/compensation", "");
        assertThat(preview.path("allowed").asBoolean()).isTrue();
        assertThat(preview.path("effects").toString()).contains("COMPENSATING").contains("CancelSalesOrder");

        HttpResponse<String> stale = operator("/api/v1/sagas/" + sagaId + "/compensation",
                "{\"expectedVersion\":" + (version() - 1) + "," + REASON + "}");
        assertThat(stale.statusCode()).isEqualTo(409);
        assertThat(OpsApi.json(stale.body()).path("code").asString()).isEqualTo("conflict-changed");

        fakeErp.clearFaults();
        HttpResponse<String> forced = operator("/api/v1/sagas/" + sagaId + "/compensation",
                "{\"expectedVersion\":" + version() + "," + REASON + "}");
        assertThat(forced.statusCode()).as(forced.body()).isEqualTo(200);
        pumpUntil(() -> sagaStatus().equals("COMPENSATED"));
        assertThat(fakeErp.orderStatus(Northwind.OPPORTUNITY_WORKED)).isEqualTo("CANCELLED");
        assertThat(jdbc.sql("SELECT string_agg(outcome, ',' ORDER BY id) FROM platform.audit_event "
                + "WHERE action = 'SAGA_COMPENSATION_FORCED'").query(String.class).single())
                .as("the stale request is audited too (docs/11 §2.5)").isEqualTo("REJECTED,SUCCEEDED");
    }

    @Test // TS-028 (FR-44, INV-04): after the pivot the preview is blocked as the real call is
    void compensationAfterThePivotIsBlockedInPreviewAndCall() {
        sf.stubFor(patch(urlEqualTo(COMPOSITE)).willReturn(aResponse().withTransformers(CompositeEcho.NAME)
                .withTransformerParameter("fail", Map.of(Northwind.OPPORTUNITY_WORKED,
                        "FIELD_CUSTOM_VALIDATION_EXCEPTION"))));
        storeOrderEvent("pe-after-pivot", Northwind.WORKED_SNAPSHOT_JSON);
        pumpUntil(() -> sagaStatus().equals("NEEDS_ATTENTION"));
        UUID sagaId = sagaId();

        JsonNode preview = dryRun("/api/v1/sagas/" + sagaId + "/compensation", "");
        assertThat(preview.path("allowed").asBoolean()).isFalse();
        assertThat(preview.path("blockedBy").path("code").asString()).isEqualTo("invalid-state");
        assertThat(preview.path("blockedBy").path("detail").asString()).contains("pivot");

        HttpResponse<String> forced = operator("/api/v1/sagas/" + sagaId + "/compensation",
                "{\"expectedVersion\":" + version() + "," + REASON + "}");
        assertThat(forced.statusCode()).isEqualTo(409);
        assertThat(OpsApi.json(forced.body()).path("code").asString()).isEqualTo("invalid-state");
    }

    private JsonNode dryRun(String path, String body) {
        HttpResponse<String> r = api.send("POST", path + "?dryRun=true", api.token("sb-operator"), body, Map.of());
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
        return OpsApi.json(r.body());
    }

    private HttpResponse<String> operator(String path, String body) {
        return api.send("POST", path, api.token("sb-operator"), body, OpsApi.actor(UUID.randomUUID().toString()));
    }

    private UUID sagaId() {
        return jdbc.sql("SELECT id FROM saga.saga_instance").query(UUID.class).single();
    }

    private long version() {
        return jdbc.sql("SELECT version FROM saga.saga_instance").query(Long.class).single();
    }

    private long audits(String action) {
        return jdbc.sql("SELECT count(*) FROM platform.audit_event WHERE action = :a").param("a", action)
                .query(Long.class).single();
    }
}
