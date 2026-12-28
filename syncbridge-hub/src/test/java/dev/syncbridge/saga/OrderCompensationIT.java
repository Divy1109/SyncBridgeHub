package dev.syncbridge.saga;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.patch;
import static com.github.tomakehurst.wiremock.client.WireMock.patchRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.syncbridge.fixtures.AbstractErpFailureIT;
import dev.syncbridge.fixtures.CompositeEcho;
import dev.syncbridge.fixtures.FakeErp.Fault;
import dev.syncbridge.fixtures.FakeErp.Kind;
import dev.syncbridge.fixtures.Northwind;
import dev.syncbridge.platform.api.ApiProblemException;
import dev.syncbridge.platform.api.AuditActor;
import dev.syncbridge.saga.application.SagaOperations;
import dev.syncbridge.saga.application.SagaSweeper;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataIntegrityViolationException;

class OrderCompensationIT extends AbstractErpFailureIT {

    @Autowired
    SagaOperations operations;

    /** The worked example with line 2 replaced by 10 × SKU-SEAL-005 at ₹180.00 (total ₹1,26,800.00). */
    static final String SEAL_SNAPSHOT = Northwind.WORKED_SNAPSHOT_JSON
            .replace("\"amountMinor\":13220000", "\"amountMinor\":12680000")
            .replace("{\"lineNo\":2,\"productCode\":\"SKU-VALVE-020\",\"erpProductId\":\"P-000102\",\"quantity\":4,"
                    + "\"unitPriceMinor\":180000}", "{\"lineNo\":2,\"productCode\":\"SKU-SEAL-005\","
                    + "\"erpProductId\":\"P-000103\",\"quantity\":10,\"unitPriceMinor\":18000}");

    @Test
    void outOfStockCancelsOrderAndReportsReason() { // TS-119, FC-19, FR-18, UC-02
        assertThat(SEAL_SNAPSHOT).contains("SKU-SEAL-005").contains("12680000");
        fakeErp.stock(Northwind.SKU_SEAL, 6);
        storeOrderEvent("pe-seal", SEAL_SNAPSHOT);

        pumpUntil(() -> sagaStatus().equals("COMPENSATED"));

        assertThat(steps()).extracting(r -> r.get("step") + ":" + r.get("status")).containsExactly(
                "ENSURE_CUSTOMER:SUCCEEDED", "CREATE_ORDER:SUCCEEDED", "RESERVE_STOCK:FAILED_PERMANENT",
                "CANCEL_ORDER:SUCCEEDED", "WRITE_BACK_FAILURE:SUCCEEDED");
        assertThat(fakeErp.orderStatus(Northwind.OPPORTUNITY_WORKED)).isEqualTo("CANCELLED");
        assertThat(fakeErp.reservations("HELD")).as("no HELD reservation").isZero();
        sf.verify(1, patchRequestedFor(urlEqualTo(COMPOSITE))
                .withRequestBody(matchingJsonPath("$.records[0].id", equalTo(Northwind.OPPORTUNITY_WORKED)))
                .withRequestBody(matchingJsonPath("$.records[0].SB_Sync_Status__c", equalTo("FAILED")))
                .withRequestBody(matchingJsonPath("$.records[0].SB_Sync_Message__c", equalTo(
                        "Insufficient stock for SKU-SEAL-005 (requested 10, available 6). ERP order SO-000123 "
                                + "cancelled."))));
    }

    @Test
    void failedCompensationEscalatesAndResumesOnRetry() { // TS-134, FC-34, FR-18, FR-19
        fakeErp.stock(Northwind.SKU_SEAL, 6);
        fakeErp.fault(Fault.of("POST", "/erp/v1/orders/[^/]+/cancellation", Kind.HTTP_500, -1));
        storeOrderEvent("pe-c2-fails", SEAL_SNAPSHOT);
        pumpUntil(() -> latestStepStatus("CANCEL_ORDER").equals("FAILED_RETRYABLE"));

        expireDeadlines();
        SagaSweeper.Result sweep = sweeper.sweepOnce();

        assertThat(sweep.stuck()).as("ALR-08 fires").isEqualTo(1);
        Map<String, Object> saga = jdbc.sql("SELECT id, status, attention_reason, version FROM saga.saga_instance")
                .query().singleRow();
        assertThat(saga).containsEntry("status", "NEEDS_ATTENTION")
                .containsEntry("attention_reason", "STEP_DEADLINE_EXCEEDED:CANCEL_ORDER");
        assertThat(steps()).extracting(r -> r.get("step")).as("nothing is marked compensated")
                .doesNotContain("WRITE_BACK_FAILURE");
        assertThat(fakeErp.orderStatus(Northwind.OPPORTUNITY_WORKED)).isEqualTo("CREATED");

        fakeErp.clearFaults();
        operations.retry((UUID) saga.get("id"), "ERP fixed", ((Number) saga.get("version")).longValue(),
                AuditActor.user("005J0000004OpsAAA", "Ops User", "OPERATOR"), null);
        pumpUntil(() -> sagaStatus().equals("COMPENSATED"));

        assertThat(fakeErp.orderStatus(Northwind.OPPORTUNITY_WORKED)).isEqualTo("CANCELLED");
        assertThat(jdbc.sql("""
                SELECT count(DISTINCT command_id) || ':' || count(*) FROM saga.saga_step_log
                 WHERE step = 'CANCEL_ORDER'""").query(String.class).single())
                .as("the retry is attempt 2 with the same command ID").isEqualTo("1:2");
        assertThat(jdbc.sql("SELECT count(*) FROM platform.audit_event WHERE action = 'SAGA_STEP_RETRIED'")
                .query(Long.class).single()).isEqualTo(1);
        assertThat(sweeper.sweepOnce().stuck()).isZero();
    }

    @Test
    void forcedCompensationAfterThePivotIsRefused() { // INV-04, API-14 precondition
        sf.stubFor(patch(urlEqualTo(COMPOSITE)).willReturn(aResponse().withTransformers(CompositeEcho.NAME)
                .withTransformerParameter("fail", Map.of(Northwind.OPPORTUNITY_WORKED,
                        "FIELD_CUSTOM_VALIDATION_EXCEPTION"))));
        storeOrderEvent("pe-force-after-pivot", Northwind.WORKED_SNAPSHOT_JSON);
        pumpUntil(() -> sagaStatus().equals("NEEDS_ATTENTION"));
        Map<String, Object> saga = jdbc.sql("SELECT id, version FROM saga.saga_instance").query().singleRow();

        assertThatThrownBy(() -> operations.forceCompensation((UUID) saga.get("id"), "customer cancelled",
                ((Number) saga.get("version")).longValue(), AuditActor.user("005J0000004OpsAAA", "Ops User",
                        "OPERATOR"), null))
                .isInstanceOf(ApiProblemException.class).hasMessageContaining("pivot");
        assertThat(sagaStatus()).isEqualTo("NEEDS_ATTENTION");
    }

    @Test
    void failureAfterThePivotNeverCompensates() { // INV-04, docs/13 §4.1, docs/10 §7
        sf.stubFor(patch(urlEqualTo(COMPOSITE)).willReturn(aResponse().withTransformers(CompositeEcho.NAME)
                .withTransformerParameter("fail", Map.of(Northwind.OPPORTUNITY_WORKED,
                        "FIELD_CUSTOM_VALIDATION_EXCEPTION"))));
        storeOrderEvent("pe-after-pivot", Northwind.WORKED_SNAPSHOT_JSON);

        pumpUntil(() -> sagaStatus().equals("NEEDS_ATTENTION"));

        assertThat(steps()).extracting(r -> r.get("step") + ":" + r.get("status")).containsExactly(
                "ENSURE_CUSTOMER:SUCCEEDED", "CREATE_ORDER:SUCCEEDED", "RESERVE_STOCK:SUCCEEDED",
                "CONFIRM_ORDER:SUCCEEDED", "WRITE_BACK:FAILED_PERMANENT");
        assertThat(fakeErp.orderStatus(Northwind.OPPORTUNITY_WORKED)).as("the ERP order stands")
                .isEqualTo("CONFIRMED");
        assertThat(jdbc.sql("SELECT attention_reason FROM saga.saga_instance").query(String.class).single())
                .startsWith("WRITE_BACK failed").contains("FIELD_CUSTOM_VALIDATION_EXCEPTION");
        pumpUntil(() -> !sf.findAll(patchRequestedFor(urlEqualTo(COMPOSITE)).withRequestBody(
                matchingJsonPath("$.records[0].SB_Sync_Status__c", equalTo("NEEDS_ATTENTION")))).isEmpty());
        assertThatThrownBy(() -> jdbc.sql("UPDATE saga.saga_instance SET status = 'COMPENSATING'").update())
                .as("the database refuses compensation after the pivot")
                .isInstanceOf(DataIntegrityViolationException.class);
    }
}
