package dev.syncbridge.fixtures;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.patch;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;

import eu.rekawek.toxiproxy.Proxy;
import java.util.List;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;

/**
 * Failure-catalogue tests of the order path (S4): the hub talks to the stateful {@link FakeErp} through a Toxiproxy
 * proxy ({@code fake-erp}) for latency and outages, and Salesforce answers every composite call with
 * {@link CompositeEcho}. Time scales: read timeout 500 ms (production 5 s), circuit window 10 calls with at least 5
 * (production 20 / 10), open 2 s (production 30 s); the thresholds and decorator order are production's.
 */
@TestPropertySource(properties = {
        "syncbridge.erp.connect-timeout=500ms",
        "syncbridge.erp.read-timeout=500ms",
        "syncbridge.erp.resilience.window-size=10",
        "syncbridge.erp.resilience.minimum-calls=5",
        "syncbridge.erp.resilience.open-duration=2s"})
public abstract class AbstractErpFailureIT extends AbstractOrderPathIT {

    protected final FakeErp fakeErp = FakeErp.shared();
    protected static final Proxy ERP_PROXY = TestToxiproxy.proxyToHost("fake-erp", FakeErp.shared().port());

    @DynamicPropertySource
    static void fakeErpUrl(DynamicPropertyRegistry r) {
        r.add("syncbridge.erp.base-url", () -> TestToxiproxy.endpoint(ERP_PROXY) + "/erp/v1");
    }

    @BeforeEach
    void resetFakes() {
        fakeErp.reset();
        TestToxiproxy.resetAll();
        sf.stubFor(patch(urlEqualTo(COMPOSITE)).willReturn(aResponse().withTransformers(CompositeEcho.NAME)));
    }

    /** An 18-character Opportunity ID per order number. */
    protected static String opportunity(int n) {
        return "006J00000F%08d".formatted(n);
    }

    /** Stores {@code count} worked-example orders, one Opportunity each, all for the Northwind account. */
    protected List<String> storeOrders(int count) {
        return IntStream.rangeClosed(1, count).mapToObj(n -> {
            String opp = opportunity(n);
            storeOrderEvent("pe-" + n, opp, Northwind.WORKED_SNAPSHOT_JSON);
            return opp;
        }).toList();
    }

    @org.springframework.beans.factory.annotation.Autowired
    protected dev.syncbridge.saga.application.SagaSweeper sweeper;

    /** Moves every armed step deadline into the past (database time), as if 15 minutes had gone by. */
    protected void expireDeadlines() {
        jdbc.sql("UPDATE saga.saga_instance SET step_deadline_at = now() - interval '1 second'"
                + " WHERE step_deadline_at IS NOT NULL").update();
    }

    protected String latestStepStatus(String step) {
        return jdbc.sql("""
                SELECT l.status FROM saga.saga_step_log l WHERE l.step = :step ORDER BY l.attempt DESC LIMIT 1""")
                .param("step", step).query(String.class).optional().orElse("NONE");
    }

    protected long outboxRows(String type) {
        return jdbc.sql("SELECT count(*) FROM messaging.outbox_event WHERE message_type = :t").param("t", type)
                .query(Long.class).single();
    }

    protected long sagas(String status) {
        return jdbc.sql("SELECT count(*) FROM saga.saga_instance WHERE status = :s").param("s", status)
                .query(Long.class).single();
    }

    protected String sagaStatus(String opportunityId) {
        return jdbc.sql("SELECT status FROM saga.saga_instance WHERE business_key = :k").param("k", opportunityId)
                .query(String.class).optional().orElse("NONE");
    }

    protected long failures(String code) {
        return jdbc.sql("SELECT count(*) FROM messaging.message_failure WHERE error_code = :c").param("c", code)
                .query(Long.class).single();
    }

    protected long circuitAudits(String toState) {
        return jdbc.sql("""
                SELECT count(*) FROM platform.audit_event
                 WHERE action = 'ERP_CIRCUIT_STATE_CHANGED' AND after::jsonb ->> 'state' = :s""")
                .param("s", toState).query(Long.class).single();
    }

    /** Sends a body straight to a FIFO queue (as a producer or SQS redrive would). */
    protected static void send(String queue, String group, String body) {
        try (var sqs = TestQueues.client()) {
            String url = sqs.getQueueUrl(b -> b.queueName(queue)).queueUrl();
            sqs.sendMessage(b -> b.queueUrl(url).messageGroupId(group)
                    .messageDeduplicationId(java.util.UUID.randomUUID().toString()).messageBody(body));
        }
    }

    protected static int queueDepth(String queue) {
        try (var sqs = TestQueues.client()) {
            String url = sqs.getQueueUrl(b -> b.queueName(queue)).queueUrl();
            var a = sqs.getQueueAttributes(b -> b.queueUrl(url).attributeNamesWithStrings(
                    "ApproximateNumberOfMessages", "ApproximateNumberOfMessagesNotVisible")).attributesAsStrings();
            return Integer.parseInt(a.get("ApproximateNumberOfMessages"))
                    + Integer.parseInt(a.get("ApproximateNumberOfMessagesNotVisible"));
        }
    }
}
