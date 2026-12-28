package dev.syncbridge.fixtures;

import static org.awaitility.Awaitility.await;

import dev.syncbridge.messaging.api.AppendedMessage;
import dev.syncbridge.messaging.api.OutboxAppender;
import dev.syncbridge.messaging.api.OutboxMessage;
import dev.syncbridge.messaging.application.OutboxClaims;
import dev.syncbridge.messaging.application.OutboxRelay;
import dev.syncbridge.messaging.application.RelaySettings;
import dev.syncbridge.messaging.port.QueuePublisher;
import dev.syncbridge.platform.api.LoopHeartbeats;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;
import software.amazon.awssdk.services.sqs.SqsClient;
import software.amazon.awssdk.services.sqs.model.Message;
import software.amazon.awssdk.services.sqs.model.MessageSystemAttributeName;

/** Outbox and relay tests (T-3.3) against PostgreSQL and the ElasticMQ FIFO queues. Relays are built per test. */
public abstract class AbstractOutboxIT extends AbstractHubIT {

    @Autowired
    protected OutboxAppender appender;
    @Autowired
    protected OutboxClaims claims;
    @Autowired
    protected QueuePublisher publisher;
    @Autowired
    protected TransactionTemplate tx;
    @Autowired
    protected JdbcClient jdbc;

    protected OutboxRelay relay(String worker, Duration lease, QueuePublisher pub) {
        return new OutboxRelay(claims, pub, new RelaySettings(10, lease, Duration.ofMillis(20), Duration.ofMillis(40),
                Duration.ofMillis(50), Duration.ofMillis(200)), worker, new SimpleMeterRegistry(),
                LoopHeartbeats.NONE);
    }

    protected AppendedMessage append(String group, String type, int seq) {
        return tx.execute(s -> appender.append(OutboxMessage.command(type, group, "order", group.substring(6),
                "{\"seq\":" + seq + "}", UUID.fromString("0193b7e2-5a10-7c3e-9d41-6f2a8b1c0e01"),
                "test:" + group + ":" + seq)));
    }

    protected long unpublished() {
        return jdbc.sql("SELECT count(*) FROM messaging.outbox_event WHERE published_at IS NULL").query(Long.class)
                .single();
    }

    /** Receives and deletes {@code expected} messages from the command queue, in delivery order. */
    protected static List<Message> receiveCommands(int expected) {
        List<Message> received = new ArrayList<>();
        try (SqsClient sqs = TestQueues.client()) {
            String url = sqs.getQueueUrl(b -> b.queueName(TestQueues.COMMANDS)).queueUrl();
            await().atMost(Duration.ofSeconds(20)).until(() -> {
                List<Message> batch = sqs.receiveMessage(b -> b.queueUrl(url).maxNumberOfMessages(10)
                        .waitTimeSeconds(1).messageAttributeNames("All")
                        .messageSystemAttributeNames(MessageSystemAttributeName.MESSAGE_GROUP_ID,
                                MessageSystemAttributeName.MESSAGE_DEDUPLICATION_ID)).messages();
                for (Message m : batch) {
                    received.add(m);
                    sqs.deleteMessage(b -> b.queueUrl(url).receiptHandle(m.receiptHandle()));
                }
                return received.size() >= expected;
            });
        }
        return received;
    }

    protected static String group(Message m) {
        return m.attributes().get(MessageSystemAttributeName.MESSAGE_GROUP_ID);
    }
}
