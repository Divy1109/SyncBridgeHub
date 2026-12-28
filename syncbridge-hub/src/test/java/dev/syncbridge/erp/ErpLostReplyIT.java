package dev.syncbridge.erp;

import static org.assertj.core.api.Assertions.assertThat;

import dev.syncbridge.fixtures.AbstractErpFailureIT;
import dev.syncbridge.fixtures.FakeErp.Call;
import dev.syncbridge.fixtures.FakeErp.Fault;
import dev.syncbridge.fixtures.FakeErp.Kind;
import dev.syncbridge.fixtures.Northwind;
import java.util.List;
import org.junit.jupiter.api.Test;

class ErpLostReplyIT extends AbstractErpFailureIT {

    @Test
    void committedButLostReplyIsRecoveredByIdempotencyKey() { // TS-133, FC-33, FR-21, FR-41
        fakeErp.fault(Fault.of("POST", "/erp/v1/orders", Kind.COMMIT_THEN_DROP, 1));
        fakeErp.fault(Fault.of("POST", "/erp/v1/orders/[^/]+/reservations", Kind.COMMIT_THEN_DROP, 1));
        storeOrderEvent("pe-lost-reply", Northwind.WORKED_SNAPSHOT_JSON);

        pumpUntil(() -> sagaStatus().equals("COMPLETED"));

        assertThat(fakeErp.orders()).as("exactly one order").isEqualTo(1);
        assertThat(fakeErp.reservations()).as("exactly one reservation").isEqualTo(1);
        List<Call> creates = fakeErp.calls().stream().filter(c -> c.path().equals("/erp/v1/orders")).toList();
        assertThat(creates).hasSize(2).extracting(Call::idempotencyKey).containsOnly(creates.getFirst()
                .idempotencyKey());
        List<Call> reserves = fakeErp.calls().stream().filter(c -> c.path().endsWith("/reservations")).toList();
        assertThat(reserves).hasSize(2).extracting(Call::idempotencyKey).containsOnly(reserves.getFirst()
                .idempotencyKey());
        assertThat(jdbc.sql("""
                SELECT count(*) FROM messaging.message_failure
                 WHERE source_kind = 'ERP_COMMAND' AND error_message LIKE 'retried in call%'""")
                .query(Long.class).single()).as("the timeline shows both retries").isEqualTo(2);
        assertThat(steps()).extracting(r -> r.get("step") + ":" + r.get("status")).containsExactly(
                "ENSURE_CUSTOMER:SUCCEEDED", "CREATE_ORDER:SUCCEEDED", "RESERVE_STOCK:SUCCEEDED",
                "CONFIRM_ORDER:SUCCEEDED", "WRITE_BACK:SUCCEEDED");
    }
}
