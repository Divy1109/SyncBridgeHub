package dev.syncbridge.sync;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.patch;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathMatching;
import static org.awaitility.Awaitility.await;

import dev.syncbridge.erp.adapter.sqs.ErpEventPoller;
import dev.syncbridge.fixtures.AbstractOrderIT;
import dev.syncbridge.fixtures.CompositeEcho;
import dev.syncbridge.fixtures.TestQueues;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.function.Supplier;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

/**
 * T-5.3 ERP event tests: events go onto QUE-03 in ElasticMQ exactly as the mock ERP publishes them (docs/12 §4.2;
 * a redelivered copy has its own deduplication ID, as ERPADM-06 sends it), and the hub's QUE-03 poller, inbox
 * processor and Salesforce writer (WireMock) run by hand.
 */
@TestPropertySource(properties = "syncbridge.sync.standard-pricebook-id=01sJ0000000StdPbAAA")
abstract class AbstractErpEventIT extends AbstractOrderIT {

    static final String OPPORTUNITY = "006J000000Opp101AA";
    static final String ORDER = "SO-000123";

    @Autowired
    ErpEventPoller events;

    @BeforeEach
    void emptyEventQueueAndAcceptWrites() {
        try (var sqs = TestQueues.client()) {
            String url = sqs.getQueueUrl(b -> b.queueName(TestQueues.EVENTS)).queueUrl();
            sqs.purgeQueue(b -> b.queueUrl(url));
        }
        sf.stubFor(patch(urlPathMatching("/services/data/v66.0/composite/sobjects.*"))
                .willReturn(aResponse().withTransformers(CompositeEcho.NAME)));
    }

    /** Sends one envelope to QUE-03; {@code copy} 0 is the original, higher numbers are redelivered copies. */
    void publish(UUID eventId, int copy, String type, String group, String aggregateType, String aggregateId,
                 String payload) {
        String body = """
                {"messageId":"%1$s","eventId":"%1$s","type":"%2$s","schemaVersion":1,"occurredAt":"%3$s",
                 "correlationId":"%4$s","aggregate":{"type":"%5$s","id":"%6$s"},"payload":%7$s}"""
                .formatted(eventId, type, T, UUID.randomUUID(), aggregateType, aggregateId, payload);
        try (var sqs = TestQueues.client()) {
            String url = sqs.getQueueUrl(b -> b.queueName(TestQueues.EVENTS)).queueUrl();
            sqs.sendMessage(b -> b.queueUrl(url).messageGroupId(group).messageBody(body)
                    .messageDeduplicationId(copy == 0 ? eventId.toString() : eventId + "-" + copy));
        }
    }

    UUID orderStatus(String status, long version, Instant at) {
        UUID id = UUID.randomUUID();
        publishOrderStatus(id, 0, status, version, at);
        return id;
    }

    void publishOrderStatus(UUID id, int copy, String status, long version, Instant at) {
        publish(id, copy, "SalesOrderStatusChanged", "sales-order:" + ORDER, "sales_order", ORDER, """
                {"orderId":"%s","externalRef":"%s","status":"%s","version":%d,"occurredAt":"%s","causedBy":null}"""
                .formatted(ORDER, OPPORTUNITY, status, version, at));
    }

    /** Poller, inbox, relay, ERP commands and writer rounds until {@code done} holds. */
    void pumpEventsUntil(Supplier<Boolean> done) {
        pumpUntil(() -> {
            events.pollOnce();
            return done.get();
        });
    }

    /** Lets every queued event reach a terminal inbox state before the writer runs (FC-09/FC-10 scenarios). */
    void intakeAll(int expectedRows) {
        await().atMost(Duration.ofSeconds(15)).until(() -> {
            events.pollOnce();
            processor.pollOnce("test-inbox");
            return jdbc.sql("""
                    SELECT count(*) FROM messaging.inbox_event
                     WHERE source = 'ERP_EVENT' AND status NOT IN ('RECEIVED')""").query(Long.class).single()
                    == expectedRows;
        });
    }

    long inboxRows() {
        return jdbc.sql("SELECT count(*) FROM messaging.inbox_event WHERE source = 'ERP_EVENT'").query(Long.class)
                .single();
    }

    String erpInboxStatus(UUID eventId) {
        return jdbc.sql("SELECT status FROM messaging.inbox_event WHERE source = 'ERP_EVENT' AND event_id = :e")
                .param("e", eventId.toString()).query(String.class).single();
    }
}
