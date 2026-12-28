package dev.syncbridge.messaging;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.syncbridge.fixtures.AbstractOutboxIT;
import dev.syncbridge.fixtures.TestQueues;
import dev.syncbridge.messaging.application.OutboxRelay;
import dev.syncbridge.messaging.port.OutboxRepository.ClaimedOutbox;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Test;
import software.amazon.awssdk.services.sqs.SqsClient;

/**
 * FC-02: the relay crashes after {@code SendMessageBatch} and before marking the row published. The row is re-sent
 * after its lease expires with the same deduplication ID, and the queue holds the message once. The ERP half of
 * FC-02 (idempotency record hit, one effect) is asserted with the ERP adapter in T-3.5.
 */
class OutboxRelayCrashIT extends AbstractOutboxIT {

    @Test
    void resendAfterCrashCreatesNoDuplicateEffect() { // TS-102, FC-02
        long id = append("order:006J000000NwTrAIAV", "CreateSalesOrder", 1).id();
        OutboxRelay crashing = relay("relay-crashed", Duration.ofMillis(300), publisher);

        List<ClaimedOutbox> claimed = crashing.claim();
        assertThat(crashing.send(claimed).values()).allMatch(r -> r.ok()); // sent … then the process dies

        await().until(() -> jdbc.sql("SELECT lease_until < now() FROM messaging.outbox_event WHERE id = :id")
                .param("id", id).query(Boolean.class).single());
        OutboxRelay restarted = relay("relay-restarted", Duration.ofSeconds(30), publisher);
        assertThat(restarted.pollOnce()).isEqualTo(1);

        assertThat(jdbc.sql("SELECT published_at IS NOT NULL FROM messaging.outbox_event WHERE id = :id")
                .param("id", id).query(Boolean.class).single()).isTrue();
        assertThat(receiveCommands(1)).hasSize(1);
        try (SqsClient sqs = TestQueues.client()) {
            String url = sqs.getQueueUrl(b -> b.queueName(TestQueues.COMMANDS)).queueUrl();
            assertThat(sqs.receiveMessage(b -> b.queueUrl(url).waitTimeSeconds(1)).messages())
                    .as("the re-send was deduplicated by the queue").isEmpty();
        }
    }
}
