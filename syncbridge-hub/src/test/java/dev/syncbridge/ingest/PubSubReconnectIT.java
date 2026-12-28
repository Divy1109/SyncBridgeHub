package dev.syncbridge.ingest;

import static dev.syncbridge.fixtures.FakePubSub.ACCOUNT_CHANNEL;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.syncbridge.fixtures.AbstractListenerIT;
import java.time.Duration;
import org.junit.jupiter.api.Test;

/** FC-12: the stream drops mid-batch; the listener reconnects from the checkpoint and loses nothing (FR-03). */
class PubSubReconnectIT extends AbstractListenerIT {

    @Test
    void droppedStreamLosesNothing() { // TS-112, FC-12
        for (int i = 1; i <= 100; i++) {
            fake.publish(ACCOUNT_CHANNEL, 10_000 + i, "evt-%03d".formatted(i), """
                    {"ChangeEventHeader":{"entityName":"Account","recordIds":["001J0000001Gen%03dAQ"],
                     "changeType":"UPDATE","changeOrigin":"com/salesforce/api/soap/66.0;client=SalesforceUI",
                     "transactionKey":"g-%d","sequenceNumber":1,"commitTimestamp":%d,"commitNumber":%d,
                     "commitUser":"005J0000004AbCdIAK","nulledFields":[],"diffFields":[],"changedFields":["Name"]},
                     "Name":"Generated account %d"}""".formatted(i, i, 1_765_540_000_000L + i, 12_000_000 + i, i));
        }
        fake.dropStreamsAfter(37);

        listener.start();

        await().atMost(Duration.ofSeconds(20)).until(() -> checkpointReplay(ACCOUNT_CHANNEL) == 10_100);
        assertThat(inboxCount(ACCOUNT_CHANNEL)).isEqualTo(4 + 1 + 100); // 4 recorded events, one exploded to 2
        assertThat(fake.subscribeCalls()).isGreaterThanOrEqualTo(3 + 2); // 3 channels + at least 2 reconnects
        assertThat(jdbc.sql("""
                SELECT count(DISTINCT event_id) FROM messaging.inbox_event WHERE event_id LIKE 'evt-%'""")
                .query(Long.class).single()).isEqualTo(100);
    }
}
