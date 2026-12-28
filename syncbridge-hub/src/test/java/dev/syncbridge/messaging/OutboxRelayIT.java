package dev.syncbridge.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import dev.syncbridge.fixtures.AbstractOutboxIT;
import dev.syncbridge.messaging.application.OutboxRelay;
import dev.syncbridge.messaging.port.QueuePublisher;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.sqs.model.Message;
import software.amazon.awssdk.services.sqs.model.MessageSystemAttributeName;

/** WF-05: head-of-group publishing (CR-03), SQS attributes (docs/12 §4.1), per-row back-off. */
class OutboxRelayIT extends AbstractOutboxIT {

    @Test
    void groupsArePublishedInOutboxOrderWithAttributesAndDeduplicationId() { // CR-03, FR-20
        for (int i = 1; i <= 3; i++) {
            append("order:006J000000NwTrAIAV", "Step" + i, i);
            append("order:006J000000NwTsBIAV", "Step" + i, i);
        }
        OutboxRelay relay = relay("relay-1", Duration.ofSeconds(30), publisher);

        while (unpublished() > 0) {
            relay.pollOnce();
        }

        List<Message> received = receiveCommands(6);
        Map<String, List<String>> byGroup = received.stream().collect(Collectors.groupingBy(m -> group(m),
                Collectors.mapping(m -> m.messageAttributes().get("type").stringValue(), Collectors.toList())));
        assertThat(byGroup.get("order:006J000000NwTrAIAV")).containsExactly("Step1", "Step2", "Step3");
        assertThat(byGroup.get("order:006J000000NwTsBIAV")).containsExactly("Step1", "Step2", "Step3");
        Message first = received.getFirst();
        assertThat(first.messageAttributes()).containsKeys("type", "schemaVersion", "correlationId", "commandId");
        String dedup = first.attributes().get(MessageSystemAttributeName.MESSAGE_DEDUPLICATION_ID);
        assertThat(jdbc.sql("SELECT sqs_message_id FROM messaging.outbox_event WHERE id = :id")
                .param("id", Long.parseLong(dedup)).query(String.class).single()).isEqualTo(first.messageId());
    }

    @Test
    void failedSendBacksOffAndHoldsTheRestOfItsGroup() { // WF-05 errors, CR-03
        long head = append("order:006J000000NwTrAIAV", "Step1", 1).id();
        append("order:006J000000NwTrAIAV", "Step2", 2);
        AtomicInteger calls = new AtomicInteger();
        QueuePublisher failingOnce = (destination, batch) -> calls.getAndIncrement() == 0
                ? batch.stream().map(o -> new QueuePublisher.Result(o.entryId(), null, "ServiceUnavailable: test"))
                        .toList()
                : publisher.send(destination, batch);
        OutboxRelay relay = relay("relay-1", Duration.ofSeconds(30), failingOnce);

        assertThat(relay.pollOnce()).isEqualTo(1); // only the head is claimable
        Map<String, Object> row = jdbc.sql("""
                SELECT attempts, last_error, next_attempt_at > now() AS backing_off, published_at IS NULL AS pending
                  FROM messaging.outbox_event WHERE id = :id""").param("id", head).query().singleRow();
        assertThat(row).containsEntry("attempts", 1).containsEntry("backing_off", true).containsEntry("pending", true);
        assertThat(relay.pollOnce()).as("the group waits for its head").isZero();

        org.awaitility.Awaitility.await().until(() -> {
            relay.pollOnce();
            return unpublished() == 0;
        });
        assertThat(receiveCommands(2)).extracting(m -> m.messageAttributes().get("type").stringValue())
                .containsExactly("Step1", "Step2");
    }
}
