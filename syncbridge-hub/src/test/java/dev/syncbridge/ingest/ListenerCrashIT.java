package dev.syncbridge.ingest;

import static dev.syncbridge.fixtures.FakePubSub.ACCOUNT_CHANNEL;
import static dev.syncbridge.fixtures.FakePubSub.ORDER_CHANNEL;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.syncbridge.fixtures.AbstractListenerIT;
import org.junit.jupiter.api.Test;

/** FC-03: crash after TX-01, then at-least-once redelivery on resubscribe (FR-02, FR-03). */
class ListenerCrashIT extends AbstractListenerIT {

    @Test
    void redeliveryAfterCrashInsertsNothingNew() { // TS-103, FC-03
        listener.start();
        await().until(() -> checkpointReplay(ACCOUNT_CHANNEL) == 2004 && checkpointReplay(ORDER_CHANNEL) == 1002);
        long before = jdbc.sql("SELECT count(*) FROM messaging.inbox_event").query(Long.class).single();

        listener.halt(); // crash: streams gone, lease not released
        fake.redeliverFromStartOnNextSubscribe();
        listener.start(); // same instance renews its own lease and resubscribes from the checkpoint

        await().until(() -> duplicateCount() > 0);
        await().until(() -> checkpointReplay(ACCOUNT_CHANNEL) == 2004 || checkpointReplay(ORDER_CHANNEL) == 1002);
        assertThat(jdbc.sql("SELECT count(*) FROM messaging.inbox_event").query(Long.class).single())
                .isEqualTo(before);
    }
}
