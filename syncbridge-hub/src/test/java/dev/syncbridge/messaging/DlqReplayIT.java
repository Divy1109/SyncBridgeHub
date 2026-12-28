package dev.syncbridge.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import dev.syncbridge.fixtures.AbstractErpFailureIT;
import dev.syncbridge.fixtures.FakeErp.Fault;
import dev.syncbridge.fixtures.FakeErp.Kind;
import dev.syncbridge.fixtures.Northwind;
import dev.syncbridge.fixtures.TestQueues;
import dev.syncbridge.messaging.adapter.sqs.DlqIngestor;
import dev.syncbridge.messaging.api.DlqMessages;
import dev.syncbridge.platform.api.ApiProblemException;
import dev.syncbridge.platform.api.AuditActor;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import software.amazon.awssdk.services.sqs.model.Message;
import software.amazon.awssdk.services.sqs.model.MessageSystemAttributeName;

class DlqReplayIT extends AbstractErpFailureIT {

    private static final AuditActor OPERATOR = AuditActor.user("005J0000004OpsAAA", "Ops User", "OPERATOR");

    @Autowired
    DlqIngestor dlqIngestor;
    @Autowired
    DlqMessages dlqMessages;

    private UUID onlyDlqRow() {
        return jdbc.sql("SELECT id FROM messaging.dlq_message").query(UUID.class).single();
    }

    private String dlqStatus() {
        return jdbc.sql("SELECT status FROM messaging.dlq_message").query(String.class).single();
    }

    @Test
    void replayOfAppliedCommandIsHarmless() { // TS-129, FC-29, FR-23, RC-12
        storeOrderEvent("pe-replay-applied", Northwind.WORKED_SNAPSHOT_JSON);
        pumpUntil(() -> sagaStatus().equals("COMPLETED"));
        Map<String, Object> create = jdbc.sql("""
                SELECT payload::text AS body, message_group_id, command_id FROM messaging.outbox_event
                 WHERE message_type = 'CreateSalesOrder'""").query().singleRow();
        // a copy of the applied command that ended in the DLQ (as after an earlier failed delivery)
        send(TestQueues.COMMANDS_DLQ, (String) create.get("message_group_id"), (String) create.get("body"));
        assertThat(dlqIngestor.pollOnce()).isEqualTo(1);
        UUID dlqId = onlyDlqRow();

        DlqMessages.Replay replay = dlqMessages.replay(dlqId, "ERP fixed, replaying the order", OPERATOR, null);
        pumpUntil(() -> !dlqStatus().equals("REPLAY_REQUESTED"));

        assertThat(replay.status()).isEqualTo("REPLAY_REQUESTED");
        assertThat(dlqStatus()).as("the saga had moved on").isEqualTo("REPLAYED_STALE");
        assertThat(fakeErp.orders()).as("the ERP answered from its idempotency record").isEqualTo(1);
        assertThat(jdbc.sql("""
                SELECT count(*) FROM messaging.outbox_event
                 WHERE command_id = :c AND message_id = :m AND payload->>'replayOf' = :d""")
                .param("c", create.get("command_id")).param("m", replay.replayMessageId()).param("d", dlqId.toString())
                .query(Long.class).single()).as("new message ID, original command ID, replayOf").isEqualTo(1);
        assertThat(sagaStatus()).isEqualTo("COMPLETED");
        assertThatThrownBy(() -> dlqMessages.replay(dlqId, "second replay attempt", OPERATOR, null))
                .isInstanceOf(ApiProblemException.class).extracting("code").isEqualTo("invalid-state");
        assertThat(jdbc.sql("SELECT count(*) FROM platform.audit_event WHERE action = 'DLQ_REPLAYED'")
                .query(Long.class).single()).isEqualTo(1);
    }

    @Test
    void replayOfAWaitingStepResumesTheSaga() { // WF-12 REPLAYED, docs/12 §3.3 DLQ after receives
        fakeErp.fault(Fault.of("POST", "/erp/v1/orders/[^/]+/reservations", Kind.HTTP_500, -1));
        storeOrderEvent("pe-replay-waiting", Northwind.WORKED_SNAPSHOT_JSON);
        pumpUntil(() -> latestStepStatus("RESERVE_STOCK").equals("FAILED_RETRYABLE"));
        redriveCommandsToDlq();
        fakeErp.clearFaults();
        assertThat(dlqIngestor.pollOnce()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT last_failure_code FROM messaging.dlq_message").query(String.class).single())
                .as("taken from ENT-13 when the message has no failureCode attribute").isEqualTo("ERP_5XX");

        dlqMessages.replay(onlyDlqRow(), "ERP back, replaying the reservation", OPERATOR, null);
        pumpUntil(() -> sagaStatus().equals("COMPLETED"));

        assertThat(dlqStatus()).isEqualTo("REPLAYED");
        assertThat(fakeErp.reservations()).isEqualTo(1);
    }

    @Test
    void discardNeedsAReasonAndIsAudited() { // API-18, WF-12 discard
        send(TestQueues.COMMANDS_DLQ, "order:" + Northwind.OPPORTUNITY_WORKED, "not json at all");
        dlqIngestor.pollOnce();
        UUID dlqId = onlyDlqRow();

        assertThatThrownBy(() -> dlqMessages.replay(dlqId, "try it again", OPERATOR, null))
                .isInstanceOf(ApiProblemException.class).hasMessageContaining("could not be parsed");
        assertThatThrownBy(() -> dlqMessages.discard(dlqId, "too short", OPERATOR, null))
                .isInstanceOf(ApiProblemException.class).extracting("status").isEqualTo(400);
        dlqMessages.discard(dlqId, "malformed test message, nothing to recover", OPERATOR, null);

        assertThat(dlqStatus()).isEqualTo("DISCARDED");
        assertThat(jdbc.sql("SELECT count(*) FROM platform.audit_event WHERE action = 'DLQ_DISCARDED'")
                .query(Long.class).single()).isEqualTo(1);
    }

    /** What SQS does after the last receive: the message moves from QUE-01 to QUE-02. */
    private static void redriveCommandsToDlq() {
        try (var sqs = TestQueues.client()) {
            String from = sqs.getQueueUrl(b -> b.queueName(TestQueues.COMMANDS)).queueUrl();
            String to = sqs.getQueueUrl(b -> b.queueName(TestQueues.COMMANDS_DLQ)).queueUrl();
            List<Message> got = await().atMost(Duration.ofSeconds(10)).until(() -> sqs.receiveMessage(b -> b
                    .queueUrl(from).maxNumberOfMessages(10).waitTimeSeconds(1)
                    .messageSystemAttributeNames(MessageSystemAttributeName.MESSAGE_GROUP_ID)).messages(),
                    l -> !l.isEmpty());
            for (Message m : got) {
                sqs.sendMessage(b -> b.queueUrl(to).messageBody(m.body()).messageDeduplicationId(m.messageId())
                        .messageGroupId(m.attributes().get(MessageSystemAttributeName.MESSAGE_GROUP_ID)));
                sqs.deleteMessage(b -> b.queueUrl(from).receiptHandle(m.receiptHandle()));
            }
        }
    }
}
