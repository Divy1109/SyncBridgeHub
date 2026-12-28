package dev.syncbridge.erp;

import static org.assertj.core.api.Assertions.assertThat;

import dev.syncbridge.fixtures.AbstractErpFailureIT;
import dev.syncbridge.fixtures.FakeErp.Fault;
import dev.syncbridge.fixtures.FakeErp.Kind;
import dev.syncbridge.fixtures.Northwind;
import dev.syncbridge.fixtures.TestQueues;
import dev.syncbridge.messaging.adapter.sqs.DlqIngestor;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class PermanentErpErrorIT extends AbstractErpFailureIT {

    @Autowired
    DlqIngestor dlqIngestor;

    @Test
    void permanentFailureSkipsRetries() { // TS-124, FC-24, FR-22, FR-23
        fakeErp.fault(Fault.of("POST", "/erp/v1/orders", Kind.HTTP_422, -1));
        storeOrderEvent("pe-422", Northwind.WORKED_SNAPSHOT_JSON);

        pumpUntil(() -> sagaStatus().equals("COMPENSATED"));

        assertThat(fakeErp.calls().stream().filter(c -> c.path().equals("/erp/v1/orders")))
                .as("no in-call or SQS retry of a 422").hasSize(1);
        assertThat(fakeErp.orders()).isZero();
        assertThat(steps()).extracting(r -> r.get("step") + ":" + r.get("status")).containsExactly(
                "ENSURE_CUSTOMER:SUCCEEDED", "CREATE_ORDER:FAILED_PERMANENT", "WRITE_BACK_FAILURE:SUCCEEDED");
        assertThat(queueDepth(TestQueues.COMMANDS)).isZero();
        assertThat(queueDepth(TestQueues.COMMANDS_DLQ)).as("dead-lettered at once").isEqualTo(1);

        assertThat(dlqIngestor.pollOnce()).isEqualTo(1);

        Map<String, Object> row = jdbc.sql("""
                SELECT d.status, d.message_type, d.last_failure_code, d.command_id = l.command_id AS same_command
                  FROM messaging.dlq_message d JOIN saga.saga_step_log l ON l.step = 'CREATE_ORDER'""")
                .query().singleRow();
        assertThat(row).containsEntry("status", "NEW").containsEntry("message_type", "CreateSalesOrder")
                .containsEntry("last_failure_code", "ERP_VALIDATION").containsEntry("same_command", true);
    }
}
