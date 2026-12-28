package dev.syncbridge.erp;

import static org.assertj.core.api.Assertions.assertThat;

import dev.syncbridge.fixtures.AbstractErpFailureIT;
import dev.syncbridge.fixtures.FakeErp.Fault;
import dev.syncbridge.fixtures.TestQueues;
import java.time.Duration;
import org.junit.jupiter.api.Test;

class ErpFlakinessIT extends AbstractErpFailureIT {

    private static final long SEED = 20261215L;

    @Test
    void thirtyPercent500sStillCompleteAllOrdersOnce() { // TS-104, FC-04, FR-22
        System.out.println("ErpFlakinessIT seed=" + SEED);
        fakeErp.fault(Fault.errorRate(0.30, SEED));
        storeOrders(50);

        pumpUntil(Duration.ofSeconds(120), () -> sagas("COMPLETED") == 50);

        assertThat(fakeErp.customers()).as("one ERP customer for the one account").isEqualTo(1);
        assertThat(fakeErp.orders()).as("one ERP order per Opportunity").isEqualTo(50);
        assertThat(fakeErp.orders("CONFIRMED")).isEqualTo(50);
        assertThat(fakeErp.reservations()).isEqualTo(50);
        assertThat(fakeErp.calls()).as("faults made the hub call more often than there are effects")
                .hasSizeGreaterThan(50 * 4);
        assertThat(jdbc.sql("""
                SELECT count(*) FROM messaging.message_failure
                 WHERE error_code = 'ERP_5XX' AND error_message LIKE 'retried in call%'""").query(Long.class).single())
                .as("in-call retries are on the commands' failure timeline").isPositive();
        assertThat(queueDepth(TestQueues.COMMANDS_DLQ)).isZero();
        assertThat(sagas("NEEDS_ATTENTION") + sagas("COMPENSATED")).isZero();
    }
}
