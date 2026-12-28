package dev.syncbridge.fixtures;

import static org.awaitility.Awaitility.await;

import com.github.tomakehurst.wiremock.WireMockServer;
import dev.syncbridge.erp.adapter.sqs.ErpCommandPoller;
import dev.syncbridge.messaging.api.InboxSource;
import dev.syncbridge.messaging.api.InboxStatus;
import dev.syncbridge.messaging.api.InboxWriter;
import dev.syncbridge.messaging.api.NewInboxEvent;
import dev.syncbridge.messaging.application.OutboxRelay;
import dev.syncbridge.salesforce.domain.SalesforceSession;
import dev.syncbridge.salesforce.port.TokenMinter;
import dev.syncbridge.sfwriter.application.SfWriter;
import dev.syncbridge.sync.application.InboxProcessor;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import dev.syncbridge.erp.adapter.resilience.ErpResilience;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.TestPropertySource;

/**
 * Order path tests (T-3.6, S4): the whole hub path for one order, driven by hand in one thread — inbox processor, outbox
 * relay to ElasticMQ, ERP command poller against the ERP in WireMock ({@code "erp"}), Salesforce writer against
 * WireMock ({@code "salesforce"}, fake token minter, no keys). {@link #pumpUntil} runs one round of each per check.
 */
@TestPropertySource(properties = {
        "syncbridge.inbox.enabled=true",
        "syncbridge.inbox.auto-start=false",
        "syncbridge.inbox.retry-delays=10ms",
        "syncbridge.sync.integration-user-id=005J0000009SyncAAA",
        "syncbridge.erp.commands.enabled=true",
        "syncbridge.erp.commands.auto-start=false",
        "syncbridge.erp.commands.wait-seconds=0",
        "syncbridge.erp.commands.retry-delays=1s",
        "syncbridge.erp.api-key=test-only-erp-key",
        "syncbridge.writer.enabled=true",
        "syncbridge.writer.auto-start=false",
        "syncbridge.saga.sweeper.enabled=true",
        "syncbridge.saga.sweeper.auto-start=false",
        "syncbridge.erp.events.enabled=true",
        "syncbridge.erp.events.auto-start=false",
        "syncbridge.erp.events.wait-seconds=0",
        "syncbridge.erp.events.retry-delays=1s",
        "syncbridge.dlq.ingestor.enabled=true",
        "syncbridge.dlq.ingestor.auto-start=false"})
@Import(AbstractOrderPathIT.OrderTestConfig.class)
public abstract class AbstractOrderPathIT extends AbstractOutboxIT {

    protected static final String CORRELATION = "0193b7e2-5a10-7c3e-9d41-6f2a8b1c0e01";
    protected static final String COMPOSITE = "/services/data/v66.0/composite/sobjects";
    protected static final Instant T = Instant.parse("2026-12-12T09:41:05Z");

    @Autowired
    protected InboxProcessor processor;
    @Autowired
    protected InboxWriter inbox;
    @Autowired
    protected ErpCommandPoller poller;
    @Autowired
    protected SfWriter writer;
    protected final WireMockServer erp = TestWireMock.server("erp");
    protected final WireMockServer sf = TestWireMock.server("salesforce");
    private OutboxRelay relay;

    @Autowired
    protected ErpResilience resilience;

    @BeforeEach
    void resetStubs() {
        resilience.breaker().reset();
        TestWireMock.reset("erp");
        TestWireMock.reset("salesforce");
        relay = relay("test-relay", Duration.ofSeconds(30), publisher);
        drainQueue();
    }

    @AfterEach
    void stopLoops() {
        poller.stop();
        processor.stop();
    }

    /** One {@code SB_Order_Submitted__e} as the listener stores it (docs/12 §4.4). */
    protected long storeOrderEvent(String eventId, String snapshotJson) {
        return storeOrderEvent(eventId, Northwind.OPPORTUNITY_WORKED, snapshotJson);
    }

    /** The same for another Opportunity: its ID replaces the worked example's in the snapshot. */
    protected long storeOrderEvent(String eventId, String opportunityId, String snapshotJson) {
        snapshotJson = snapshotJson.replace(Northwind.OPPORTUNITY_WORKED, opportunityId);
        String payload = """
                {"Opportunity_Id__c":"%s","Correlation_Id__c":"%s","Schema_Version__c":1.0,"Snapshot_Json__c":%s}"""
                .formatted(opportunityId, CORRELATION,
                        jdbc.sql("SELECT to_json(CAST(:s AS text))::text").param("s", snapshotJson)
                                .query(String.class).single());
        NewInboxEvent row = new NewInboxEvent(InboxSource.SF_PLATFORM_EVENT, eventId, "/event/SB_Order_Submitted__e",
                null, "opportunity", opportunityId, "ORDER_SUBMITTED", T, null,
                Northwind.USER_SUBMITTER, null, List.of(), "SB_Order_Submitted__e-v1", payload,
                UUID.fromString(CORRELATION), InboxStatus.RECEIVED, null, null);
        tx.executeWithoutResult(s -> inbox.store(List.of(row)));
        return jdbc.sql("SELECT id FROM messaging.inbox_event WHERE source = 'SF_PLATFORM_EVENT' AND event_id = :e")
                .param("e", eventId).query(Long.class).single();
    }

    /** Runs inbox → relay → ERP poller → writer rounds until {@code done} holds (20 s at most). */
    protected void pumpUntil(Supplier<Boolean> done) {
        pumpUntil(Duration.ofSeconds(20), done);
    }

    protected void pumpUntil(Duration atMost, Supplier<Boolean> done) {
        try {
            await().atMost(atMost).pollInterval(Duration.ofMillis(10)).until(() -> {
                processor.pollOnce("test-inbox");
                relay.pollOnce();
                poller.pollOnce();
                writer.pollOnce();
                return done.get();
            });
        } catch (org.awaitility.core.ConditionTimeoutException e) {
            throw new AssertionError(e.getMessage() + "\n" + diagnostics(), e);
        }
    }

    /** Saga, step and failure rows for a timed-out pump (the test report shows what was reached). */
    protected String diagnostics() {
        StringBuilder sb = new StringBuilder("sagas by status: ").append(jdbc.sql("""
                SELECT status, count(*) AS n, min(failure_reason) AS reason FROM saga.saga_instance GROUP BY status""")
                .query().listOfRows());
        sb.append("\nlast steps: ").append(jdbc.sql("""
                SELECT step, status, error_code, left(error_detail, 200) AS message FROM saga.saga_step_log
                 ORDER BY id DESC LIMIT 8""").query().listOfRows());
        sb.append("\nfailures: ").append(jdbc.sql("""
                SELECT source_kind, error_code, count(*) AS n, min(left(error_message, 200)) AS message
                  FROM messaging.message_failure GROUP BY source_kind, error_code""").query().listOfRows());
        return sb.toString();
    }

    protected String sagaStatus() {
        return jdbc.sql("SELECT status FROM saga.saga_instance WHERE business_key = :k")
                .param("k", Northwind.OPPORTUNITY_WORKED).query(String.class).optional().orElse("NONE");
    }

    protected List<Map<String, Object>> steps() {
        return jdbc.sql("""
                SELECT l.step, l.status, l.command_id IS NOT NULL AS has_command
                  FROM saga.saga_step_log l JOIN saga.saga_instance s ON s.id = l.saga_id
                 WHERE s.business_key = :k ORDER BY l.id""")
                .param("k", Northwind.OPPORTUNITY_WORKED).query().listOfRows();
    }

    protected String inboxStatus(long id) {
        return jdbc.sql("SELECT status FROM messaging.inbox_event WHERE id = :id").param("id", id)
                .query(String.class).single();
    }

    private static void drainQueue() {
        try (var sqs = TestQueues.client()) {
            String url = sqs.getQueueUrl(b -> b.queueName(TestQueues.COMMANDS)).queueUrl();
            sqs.purgeQueue(b -> b.queueUrl(url));
        }
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class OrderTestConfig {
        @Bean
        @Primary
        TokenMinter fakeTokenMinter() {
            return () -> new SalesforceSession("test-access-token", TestWireMock.baseUrl("salesforce"),
                    "00DJ0000000SyncAAA", Instant.now());
        }
    }
}
