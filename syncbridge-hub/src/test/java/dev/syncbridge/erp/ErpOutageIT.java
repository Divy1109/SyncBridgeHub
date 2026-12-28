package dev.syncbridge.erp;

import static org.assertj.core.api.Assertions.assertThat;

import dev.syncbridge.fixtures.AbstractErpFailureIT;
import dev.syncbridge.fixtures.TestQueues;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;

class ErpOutageIT extends AbstractErpFailureIT {

    @Test
    void outageStopsPollingAndResumesWithoutDlq() throws Exception { // TS-106, FC-06, FR-22, UC-03
        ERP_PROXY.disable();
        List<String> opportunities = storeOrders(6);

        pumpUntil(Duration.ofSeconds(60), () -> circuitAudits("OPEN") >= 1 && !resilience.allowsPolling());

        int callsWhileOpen = fakeErp.calls().size();
        assertThat(poller.pollOnce()).as("no receive while the circuit is OPEN").isZero();
        assertThat(queueDepth(TestQueues.COMMANDS)).as("commands wait in QUE-01").isPositive();
        assertThat(fakeErp.calls()).hasSize(callsWhileOpen);

        ERP_PROXY.enable();
        pumpUntil(Duration.ofSeconds(90), () -> sagas("COMPLETED") == opportunities.size());

        assertThat(queueDepth(TestQueues.COMMANDS_DLQ)).as("an outage never dead-letters").isZero();
        assertThat(fakeErp.customers()).isEqualTo(1);
        assertThat(fakeErp.orders()).isEqualTo(6);
        assertThat(circuitAudits("CLOSED")).isPositive();
    }
}
