package dev.syncbridge.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.syncbridge.fixtures.AbstractErpFailureIT;
import dev.syncbridge.fixtures.ChildHubs;
import dev.syncbridge.fixtures.FakeErp.Fault;
import dev.syncbridge.fixtures.FakeErp.Kind;
import dev.syncbridge.fixtures.HubProcess;
import dev.syncbridge.fixtures.Northwind;
import dev.syncbridge.fixtures.TestDatabase;
import dev.syncbridge.fixtures.TestQueues;
import dev.syncbridge.fixtures.TestToxiproxy;
import eu.rekawek.toxiproxy.Proxy;
import java.time.Duration;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.sqs.model.QueueAttributeName;

/**
 * FC-14: PostgreSQL unreachable from a running hub (Toxiproxy cuts every connection). The 60 s of docs/17 is scaled to
 * 10 s; consumer retries are 3 s apart so the outage spans several receives without reaching the redrive limit.
 */
class DatabaseOutageIT extends AbstractErpFailureIT {

    private static final Proxy DB_PROXY = TestToxiproxy.proxyToHost("postgres", TestDatabase.hostPort());

    @AfterEach
    void reconnect() throws Exception {
        DB_PROXY.enable();
        fakeErp.releaseHolds();
    }

    private static long commandsOnTheQueue() {
        try (var sqs = TestQueues.client()) {
            String url = sqs.getQueueUrl(b -> b.queueName(TestQueues.COMMANDS)).queueUrl();
            Map<QueueAttributeName, String> a = sqs.getQueueAttributes(b -> b.queueUrl(url).attributeNames(
                    QueueAttributeName.APPROXIMATE_NUMBER_OF_MESSAGES,
                    QueueAttributeName.APPROXIMATE_NUMBER_OF_MESSAGES_NOT_VISIBLE)).attributes();
            return Long.parseLong(a.get(QueueAttributeName.APPROXIMATE_NUMBER_OF_MESSAGES))
                    + Long.parseLong(a.get(QueueAttributeName.APPROXIMATE_NUMBER_OF_MESSAGES_NOT_VISIBLE));
        }
    }

    @Test
    void noAcknowledgementWithoutDurability() throws Exception { // TS-114, FC-14, NFR-02
        fakeErp.fault(Fault.of("POST", "/erp/v1/orders", Kind.COMMIT_THEN_HOLD, 1));
        storeOrderEvent("pe-db-outage", Northwind.WORKED_SNAPSHOT_JSON);

        try (HubProcess hub = ChildHubs.start("db-outage", TestDatabase.jdbcUrlVia(TestToxiproxy.endpoint(DB_PROXY)),
                fakeErp, sf, "--syncbridge.erp.commands.retry-delays=3s")) {
            await("order created in the ERP").atMost(Duration.ofSeconds(60))
                    .until(() -> fakeErp.orders() == 1 && latestStepStatus("CREATE_ORDER").equals("DISPATCHED"));

            DB_PROXY.disable();
            fakeErp.releaseHolds(); // the answer arrives while the database is away

            await("the command stays on SQS for the whole outage").during(Duration.ofSeconds(10))
                    .atMost(Duration.ofSeconds(12)).until(() -> commandsOnTheQueue() >= 1);
            assertThat(latestStepStatus("CREATE_ORDER")).isEqualTo("DISPATCHED");
            assertThat(hub.tail()).as("the hub saw the outage").containsAnyOf("Connection", "connection");

            DB_PROXY.enable();
            try {
                await("saga completed after the outage").atMost(Duration.ofSeconds(60))
                        .until(() -> sagaStatus().equals("COMPLETED"));
            } catch (RuntimeException e) {
                throw new AssertionError(diagnostics() + "\n" + hub.threadDump() + "\n--- hub log ---\n" + hub.tail(),
                        e);
            }
        }

        assertThat(fakeErp.orders()).as("one ERP order").isEqualTo(1);
        assertThat(fakeErp.customers()).isEqualTo(1);
        assertThat(fakeErp.reservations("CONSUMED")).as("consumed by the confirmation").isEqualTo(1);
        assertThat(fakeErp.calls().stream().filter(c -> c.method().equals("POST") && c.path().equals("/erp/v1/orders"))
                .map(c -> c.idempotencyKey()).distinct()).as("redelivered with the same command ID").hasSize(1);
        assertThat(queueDepth(TestQueues.COMMANDS_DLQ)).as("nothing dead-lettered").isZero();
        assertThat(commandsOnTheQueue()).isZero();
    }
}
