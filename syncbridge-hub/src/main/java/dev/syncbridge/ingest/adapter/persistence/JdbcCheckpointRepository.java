package dev.syncbridge.ingest.adapter.persistence;

import dev.syncbridge.ingest.port.CheckpointRepository;
import dev.syncbridge.ingest.port.ListenerCheckpoint;
import dev.syncbridge.ingest.port.ReplayId;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** ENT-02 ({@code ingest.listener_checkpoint}); fencing with {@code leader_epoch <= :epoch} (RC-05, TX-01). */
@Repository
class JdbcCheckpointRepository implements CheckpointRepository {

    private final JdbcClient jdbc;

    JdbcCheckpointRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<ListenerCheckpoint> find(String channel) {
        return jdbc.sql("""
                SELECT channel, replay_id, last_event_id, last_event_commit_ts, subscription_state, leader_epoch
                  FROM ingest.listener_checkpoint WHERE channel = :channel""")
                .param("channel", channel)
                .query((rs, n) -> {
                    Timestamp ts = rs.getTimestamp("last_event_commit_ts");
                    return new ListenerCheckpoint(rs.getString("channel"), ReplayId.of(rs.getBytes("replay_id")),
                            rs.getString("last_event_id"), ts == null ? null : ts.toInstant(),
                            rs.getString("subscription_state"), rs.getLong("leader_epoch"));
                }).optional();
    }

    @Override
    public boolean advance(String channel, ReplayId replayId, @Nullable String lastEventId, @Nullable Instant commitTs,
                           long epoch, String instance) {
        return jdbc.sql("""
                INSERT INTO ingest.listener_checkpoint AS c (channel, replay_id, last_event_id, last_event_commit_ts,
                       last_received_at, subscription_state, leader_epoch, updated_by, updated_at)
                VALUES (:channel, :replayId, :eventId, :commitTs, now(), 'ACTIVE', :epoch, :instance, now())
                ON CONFLICT (channel) DO UPDATE
                   SET replay_id = EXCLUDED.replay_id,
                       last_event_id = COALESCE(EXCLUDED.last_event_id, c.last_event_id),
                       last_event_commit_ts = COALESCE(EXCLUDED.last_event_commit_ts, c.last_event_commit_ts),
                       last_received_at = now(), subscription_state = 'ACTIVE', leader_epoch = EXCLUDED.leader_epoch,
                       updated_by = EXCLUDED.updated_by, updated_at = now()
                 WHERE c.leader_epoch <= EXCLUDED.leader_epoch""")
                .param("channel", channel)
                .param("replayId", replayId.bytes())
                .param("eventId", lastEventId)
                .param("commitTs", commitTs == null ? null : Timestamp.from(commitTs))
                .param("epoch", epoch)
                .param("instance", instance)
                .update() == 1;
    }

    @Override
    public boolean caughtUp(String channel, ReplayId latest, long epoch, String instance) {
        return jdbc.sql("""
                INSERT INTO ingest.listener_checkpoint AS c (channel, replay_id, last_event_commit_ts,
                       last_received_at, subscription_state, leader_epoch, updated_by, updated_at)
                VALUES (:channel, :replayId, now(), now(), 'ACTIVE', :epoch, :instance, now())
                ON CONFLICT (channel) DO UPDATE
                   SET replay_id = EXCLUDED.replay_id, last_event_commit_ts = now(), last_received_at = now(),
                       subscription_state = 'ACTIVE', leader_epoch = EXCLUDED.leader_epoch,
                       updated_by = EXCLUDED.updated_by, updated_at = now()
                 WHERE c.leader_epoch <= EXCLUDED.leader_epoch""")
                .param("channel", channel)
                .param("replayId", latest.bytes())
                .param("epoch", epoch)
                .param("instance", instance)
                .update() == 1;
    }

    @Override
    public boolean markState(String channel, String state, long epoch, String instance) {
        return jdbc.sql("""
                UPDATE ingest.listener_checkpoint
                   SET subscription_state = :state, leader_epoch = :epoch, updated_by = :instance, updated_at = now()
                 WHERE channel = :channel AND leader_epoch <= :epoch""")
                .param("state", state).param("epoch", epoch).param("instance", instance).param("channel", channel)
                .update() == 1;
    }
}
