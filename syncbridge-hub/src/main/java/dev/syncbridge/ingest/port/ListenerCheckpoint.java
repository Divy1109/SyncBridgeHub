package dev.syncbridge.ingest.port;

import java.time.Instant;
import org.jspecify.annotations.Nullable;

/** ENT-02 row. */
public record ListenerCheckpoint(String channel, ReplayId replayId, @Nullable String lastEventId,
                                 @Nullable Instant lastEventCommitTs, String subscriptionState, long leaderEpoch) {
}
