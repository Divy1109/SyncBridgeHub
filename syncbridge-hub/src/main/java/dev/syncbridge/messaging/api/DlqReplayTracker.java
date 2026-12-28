package dev.syncbridge.messaging.api;

import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * Closes a DLQ replay (WF-12) when the replayed message is processed, inside the consumer's outcome transaction:
 * {@link #lock} first (lock level 3, before the owner's rows), then {@link #finish} once the owner said whether it
 * applied the outcome.
 */
public interface DlqReplayTracker {

    /** Locks the DLQ row; true if it is waiting for this replay ({@code REPLAY_REQUESTED}). */
    boolean lock(UUID dlqMessageId);

    /** {@code REPLAYED} if the owner applied the outcome, {@code REPLAYED_STALE} if its record had moved on. */
    void finish(UUID dlqMessageId, boolean applied, @Nullable String outcomeCode);
}
