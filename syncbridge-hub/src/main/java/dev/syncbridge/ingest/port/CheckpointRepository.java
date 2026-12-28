package dev.syncbridge.ingest.port;

import java.time.Instant;
import java.util.Optional;
import org.jspecify.annotations.Nullable;

/** ENT-02 persistence. Every write is fenced: it changes nothing when a newer leader epoch already wrote (RC-05). */
public interface CheckpointRepository {

    Optional<ListenerCheckpoint> find(String channel);

    /**
     * Upserts the position of {@code channel} with state {@code ACTIVE}; {@code lastEventId}/{@code commitTs} null keep
     * the stored values (keep-alive).
     *
     * @return false when fenced out (a newer epoch owns the row)
     */
    boolean advance(String channel, ReplayId replayId, @Nullable String lastEventId, @Nullable Instant commitTs,
                    long epoch, String instance);

    /**
     * Keep-alive (FC-48): the channel is at its latest position, so it is read through the database's now. Moves the
     * replay ID and sets {@code last_event_commit_ts} (read-through time, used for lag and gap windows) to now; keeps
     * the last event ID.
     *
     * @return false when fenced out (a newer epoch owns the row)
     */
    boolean caughtUp(String channel, ReplayId latest, long epoch, String instance);

    /** Sets the subscription state if the row exists and the epoch is current; false when fenced or absent. */
    boolean markState(String channel, String state, long epoch, String instance);
}
