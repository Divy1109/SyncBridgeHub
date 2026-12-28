package dev.syncbridge.erp;

import static org.assertj.core.api.Assertions.assertThat;

import dev.syncbridge.erp.adapter.sqs.ErpEventPoller;
import dev.syncbridge.fixtures.AbstractErpFailureIT;
import dev.syncbridge.fixtures.TestQueues;
import dev.syncbridge.messaging.adapter.sqs.DlqIngestor;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

class PoisonMessageIT extends AbstractErpFailureIT {

    private static final String GROUP = "sales-order:SO-000123";
    private static final String MALFORMED = "{\"eventId\":\"not-closed\",\"type\":\"SalesOrderStatusChanged\"";
    private static final String VALID = """
            {"messageId":"0193b8f0-0000-7000-8000-000000000a01","eventId":"0193b8f0-0000-7000-8000-000000000a01",
             "type":"SalesOrderStatusChanged","schemaVersion":1,"occurredAt":"2026-12-12T10:02:00Z",
             "correlationId":"0193b8e2-7c41-7a10-9a8e-2f4c5d6e7f80",
             "aggregate":{"type":"sales_order","id":"SO-000123"},
             "payload":{"orderId":"SO-000123","externalRef":"006J000000NwTrAIAV","status":"SHIPPED","version":3,
                        "occurredAt":"2026-12-12T10:02:00Z","causedBy":null}}""";

    @Autowired
    ErpEventPoller events;
    @Autowired
    DlqIngestor dlqIngestor;

    @Test
    void malformedMessageIsDeadLetteredAtOnce() { // TS-123, FC-23, FR-23
        send(TestQueues.EVENTS, GROUP, MALFORMED);
        send(TestQueues.EVENTS, GROUP, VALID);

        assertThat(events.pollOnce()).isEqualTo(2);

        assertThat(queueDepth(TestQueues.EVENTS)).as("group unblocked, nothing left").isZero();
        assertThat(jdbc.sql("""
                SELECT entity || ':' || entity_id || ':' || event_type FROM messaging.inbox_event
                 WHERE source = 'ERP_EVENT'""").query(String.class).list())
                .as("the next event of the group is stored").containsExactly("sales_order:SO-000123:STATUS_CHANGED");
        assertThat(jdbc.sql("""
                SELECT error_class || ':' || error_code || ':' || attempt FROM messaging.message_failure
                 WHERE source_kind = 'ERP_EVENT'""").query(String.class).single())
                .as("dead-lettered on the first receive").isEqualTo("POISON:DESERIALIZATION_FAILED:1");
        assertThat(queueDepth(TestQueues.EVENTS_DLQ)).isEqualTo(1);

        assertThat(dlqIngestor.pollOnce()).isEqualTo(1);

        Map<String, Object> row = jdbc.sql("""
                SELECT queue_name, status, body->>'unparsed' AS raw, last_failure_code, message_group_id
                  FROM messaging.dlq_message""").query().singleRow();
        assertThat(row).containsEntry("queue_name", TestQueues.EVENTS_DLQ).containsEntry("status", "NEW")
                .containsEntry("raw", MALFORMED).containsEntry("last_failure_code", "DESERIALIZATION_FAILED")
                .containsEntry("message_group_id", GROUP);
        assertThat(queueDepth(TestQueues.EVENTS_DLQ)).as("deleted after the ingest commit").isZero();
        assertThat(dlqIngestor.pollOnce()).isZero();
    }
}
