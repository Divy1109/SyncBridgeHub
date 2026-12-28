package dev.syncbridge.erp;

import static org.assertj.core.api.Assertions.assertThat;

import dev.syncbridge.fixtures.AbstractErpFailureIT;
import dev.syncbridge.fixtures.FakeErp.Call;
import eu.rekawek.toxiproxy.model.ToxicDirection;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;

class ErpTimeoutIT extends AbstractErpFailureIT {

    @Test
    void timeoutsRetryWithSameIdempotencyKey() throws Exception { // TS-105, FC-05, FR-22
        // replies 800 ms late against a 500 ms read timeout (production: 6 s against 5 s)
        ERP_PROXY.toxics().latency("slow-erp", ToxicDirection.DOWNSTREAM, 800);
        List<String> opportunities = storeOrders(6);

        pumpUntil(Duration.ofSeconds(60), () -> circuitAudits("OPEN") >= 1);

        assertThat(failures("ERP_TIMEOUT")).as("each attempt timed out").isGreaterThanOrEqualTo(3);
        Map<String, Long> callsPerKey = fakeErp.calls().stream()
                .collect(Collectors.groupingBy(Call::idempotencyKey, Collectors.counting()));
        assertThat(callsPerKey.values()).as("in-call retries reuse the command's Idempotency-Key").contains(3L);
        assertThat(resilience.allowsPolling()).as("OPEN stops polling").isFalse();
        assertThat(poller.pollOnce()).isZero();

        ERP_PROXY.toxics().get("slow-erp").remove();
        pumpUntil(Duration.ofSeconds(60), () -> sagas("COMPLETED") == opportunities.size());

        assertThat(fakeErp.customers()).isEqualTo(1);
        assertThat(fakeErp.orders()).as("timed-out replays had no second effect").isEqualTo(6);
        assertThat(fakeErp.reservations()).isEqualTo(6);
        assertThat(circuitAudits("HALF_OPEN")).isPositive();
        assertThat(circuitAudits("CLOSED")).isPositive();
    }
}
