package dev.syncbridge.saga;

import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.patchRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import dev.syncbridge.fixtures.AbstractErpFailureIT;
import dev.syncbridge.fixtures.FakeErp.Fault;
import dev.syncbridge.fixtures.FakeErp.Kind;
import dev.syncbridge.fixtures.Northwind;
import dev.syncbridge.platform.api.AuditActor;
import dev.syncbridge.platform.api.FlowControl;
import dev.syncbridge.platform.domain.FlowId;
import dev.syncbridge.saga.application.SagaSweeper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class SagaTimeoutIT extends AbstractErpFailureIT {

    @Autowired
    FlowControl flows;

    @AfterEach
    void resumeSagaFlow() {
        if (!flows.isRunning(FlowId.ORDER_SAGA)) {
            flows.change(FlowId.ORDER_SAGA, true, "test resume", AuditActor.system("test"),
                    flows.get(FlowId.ORDER_SAGA).version());
        }
    }

    @Test
    void lateSuccessResumesSaga() { // TS-126, FC-26, FR-19, WF-14
        // one delivery's three attempts fail; the SQS redelivery after the sweep succeeds (the "late reply")
        fakeErp.fault(Fault.of("POST", "/erp/v1/orders/[^/]+/reservations", Kind.HTTP_500, 3));
        storeOrderEvent("pe-late", Northwind.WORKED_SNAPSHOT_JSON);
        pumpUntil(() -> latestStepStatus("RESERVE_STOCK").equals("FAILED_RETRYABLE"));

        expireDeadlines();
        SagaSweeper.Result sweep = sweeper.sweepOnce();

        assertThat(sweep.markedOverdue()).isEqualTo(1);
        assertThat(sweep.stuck()).as("ALR-08 gauge").isEqualTo(1);
        assertThat(sagaStatus()).isEqualTo("NEEDS_ATTENTION");
        assertThat(jdbc.sql("SELECT attention_reason FROM saga.saga_instance").query(String.class).single())
                .isEqualTo("STEP_DEADLINE_EXCEEDED:RESERVE_STOCK");

        pumpUntil(() -> sagaStatus().equals("COMPLETED"));

        assertThat(outboxRows("ConfirmSalesOrder")).as("no duplicate dispatch").isEqualTo(1);
        assertThat(outboxRows("ReserveStock")).isEqualTo(1);
        assertThat(steps()).extracting(r -> r.get("step") + ":" + r.get("status")).containsExactly(
                "ENSURE_CUSTOMER:SUCCEEDED", "CREATE_ORDER:SUCCEEDED", "RESERVE_STOCK:SUCCEEDED",
                "CONFIRM_ORDER:SUCCEEDED", "WRITE_BACK:SUCCEEDED");
        assertThat(fakeErp.reservations()).isEqualTo(1);
        sf.verify(1, patchRequestedFor(urlEqualTo(COMPOSITE))
                .withRequestBody(matchingJsonPath("$.records[0].SB_Sync_Status__c", equalTo("NEEDS_ATTENTION"))));
        // the Opportunity's write-back; since FC-45 the Account's customer-ID write also says SYNCED
        sf.verify(1, patchRequestedFor(urlEqualTo(COMPOSITE))
                .withRequestBody(matchingJsonPath("$.records[0].attributes.type", equalTo("Opportunity")))
                .withRequestBody(matchingJsonPath("$.records[0].SB_Sync_Status__c", equalTo("SYNCED"))));
        assertThat(sweeper.sweepOnce().stuck()).isZero();
    }

    @Test
    void sagaStartedWhilePausedIsDispatchedWhenTheFlowResumes() { // WF-03 flow switch, WF-14 pending dispatch
        flows.change(FlowId.ORDER_SAGA, false, "test pause", AuditActor.system("test"),
                flows.get(FlowId.ORDER_SAGA).version());
        storeOrderEvent("pe-paused", Northwind.WORKED_SNAPSHOT_JSON);
        pumpUntil(() -> sagaStatus().equals("STARTED"));
        expireDeadlines();

        assertThat(sweeper.sweepOnce().markedOverdue()).as("a paused flow suspends deadlines").isZero();
        assertThat(sagaStatus()).isEqualTo("STARTED");
        assertThat(outboxRows("EnsureCustomer")).isZero();

        flows.change(FlowId.ORDER_SAGA, true, "test resume", AuditActor.system("test"),
                flows.get(FlowId.ORDER_SAGA).version());
        assertThat(sweeper.sweepOnce().dispatched()).isEqualTo(1);
        assertThat(sagaStatus()).as("re-armed and running").isEqualTo("RUNNING");

        pumpUntil(() -> sagaStatus().equals("COMPLETED"));
        assertThat(outboxRows("EnsureCustomer")).isEqualTo(1);
    }
}
