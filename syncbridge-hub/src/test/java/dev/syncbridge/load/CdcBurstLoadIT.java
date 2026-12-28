package dev.syncbridge.load;

import static dev.syncbridge.fixtures.FakePubSub.ACCOUNT_CHANNEL;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.syncbridge.fixtures.AbstractListenerIT;
import java.time.Duration;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.TestPropertySource;

/**
 * NT-01 (docs/17 §6): 5,000 Account change events through the gRPC fake as fast as the listener takes them, with the
 * inbox processor on. Measures ingest rate, the time from receipt to processing, and losses. Local numbers only.
 */
@Tag("load")
@TestPropertySource(properties = {"syncbridge.inbox.enabled=true", "syncbridge.inbox.auto-start=true"})
class CdcBurstLoadIT extends AbstractListenerIT {

    private static final int EVENTS = 5_000;

    @Test // NT-01: zero loss; numbers recorded
    void fiveThousandChangeEventsArriveOnceAndAreProcessed() {
        for (int i = 1; i <= EVENTS; i++) {
            fake.publish(ACCOUNT_CHANNEL, 100_000 + i, "nt01-%05d".formatted(i), """
                    {"ChangeEventHeader":{"entityName":"Account","recordIds":["001J0002L%07dAQ"],
                     "changeType":"UPDATE","changeOrigin":"com/salesforce/api/soap/66.0;client=SalesforceUI",
                     "transactionKey":"nt01-%d","sequenceNumber":1,"commitTimestamp":%d,"commitNumber":%d,
                     "commitUser":"005J0000004AbCdIAK","nulledFields":[],"diffFields":[],"changedFields":["Name"]},
                     "Name":"Load account %d"}""".formatted(i % 500, i, 1_765_600_000_000L + i, 20_000_000 + i, i));
        }
        long start = System.nanoTime();
        listener.start();

        await().atMost(Duration.ofMinutes(10)).pollInterval(Duration.ofMillis(200))
                .until(() -> checkpointReplay(ACCOUNT_CHANNEL) == 100_000 + EVENTS);
        double ingestSeconds = (System.nanoTime() - start) / 1e9;
        await().atMost(Duration.ofMinutes(15)).pollInterval(Duration.ofMillis(500)).until(() -> jdbc.sql("""
                SELECT count(*) FROM messaging.inbox_event
                 WHERE event_id LIKE 'nt01-%' AND status IN ('RECEIVED', 'NEEDS_FETCH')""").query(Long.class).single() == 0);
        double totalSeconds = (System.nanoTime() - start) / 1e9;

        long stored = jdbc.sql("SELECT count(DISTINCT event_id) FROM messaging.inbox_event WHERE event_id LIKE 'nt01-%'")
                .query(Long.class).single();
        List<Double> lag = jdbc.sql("""
                SELECT extract(epoch FROM processed_at - received_at)::float8 FROM messaging.inbox_event
                 WHERE event_id LIKE 'nt01-%' AND processed_at IS NOT NULL""").query(Double.class).list();
        List<String> outcomes = jdbc.sql("""
                SELECT status || ':' || count(*) FROM messaging.inbox_event WHERE event_id LIKE 'nt01-%'
                 GROUP BY status ORDER BY status""").query(String.class).list();

        new LoadReport("NT-01", "5,000 Account CDC events through the gRPC fake; listener and 4 inbox workers in one JVM")
                .put("eventsPublished", EVENTS).put("eventsStored", stored).put("losses", EVENTS - stored)
                .put("ingestSeconds", LoadReport.round(ingestSeconds))
                .put("ingestEventsPerSecond", LoadReport.round(EVENTS / ingestSeconds))
                .put("allProcessedSeconds", LoadReport.round(totalSeconds))
                .put("inboxOutcomes", outcomes)
                .distribution("receivedToProcessedSeconds", lag).write();
        assertThat(stored).isEqualTo(EVENTS);
    }
}
