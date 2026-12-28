package dev.syncbridge.ingest;

import static org.assertj.core.api.Assertions.assertThat;

import dev.syncbridge.fixtures.AbstractHubIT;
import dev.syncbridge.ingest.api.IngestReads;
import dev.syncbridge.ingest.application.ListenerBatchService;
import dev.syncbridge.ingest.port.ReplayId;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

/** ALR-04 (NFR-05): listener lag is how far behind the channel the hub has read, not how long the channel was quiet. */
class ListenerLagIT extends AbstractHubIT {

    static final String CHANNEL = "/data/OpportunityChangeEvent";

    @Autowired
    JdbcClient jdbc;
    @Autowired
    ListenerBatchService batches;
    @Autowired
    IngestReads reads;

    @BeforeEach
    void channelWhoseLastEventWasTwoHoursAgo() {
        jdbc.sql("""
                INSERT INTO ingest.listener_checkpoint (channel, replay_id, last_event_id, last_event_commit_ts,
                       last_received_at, leader_epoch, updated_by)
                VALUES (:c, '\\x0102', 'e-1', now() - interval '2 hours', now() - interval '2 hours', 3, 'test')
                ON CONFLICT (channel) DO UPDATE SET replay_id = EXCLUDED.replay_id,
                       last_event_commit_ts = EXCLUDED.last_event_commit_ts,
                       last_received_at = EXCLUDED.last_received_at, leader_epoch = 3""")
                .param("c", CHANNEL).update();
    }

    @Test
    void aQuietChannelThatStillSendsKeepAlivesHasNoLag() { // FC-48: ALR-04 fired an hour after the last order
        batches.storeKeepAlive(CHANNEL, ReplayId.of(new byte[] {1, 3}), 3, "test");

        assertThat(lag()).isBetween(0L, 5L);
    }

    @Test
    void aListenerThatStoppedReadingFallsFurtherBehind() { // FC-48, RB-04: lag must grow while nothing is read
        assertThat(lag()).isBetween(7200L, 7260L);
    }

    private long lag() {
        Map<String, Object> channel = reads.channels().stream().filter(c -> CHANNEL.equals(c.get("channel")))
                .findFirst().orElseThrow();
        return ((Number) channel.get("lagSeconds")).longValue();
    }
}
