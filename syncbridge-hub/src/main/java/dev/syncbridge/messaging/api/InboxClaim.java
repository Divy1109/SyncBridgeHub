package dev.syncbridge.messaging.api;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * An inbox row claimed by one worker under a lease (TX-02). {@code claimedBy} is the worker's identity; every later
 * status change re-validates it with the lease (RC-11), so a worker whose lease expired cannot apply.
 */
public record InboxClaim(long id, InboxSource source, String eventId, String entity, String entityId, String eventType,
                         @Nullable Instant sourceTimestamp, @Nullable String sourceVersion, @Nullable String commitUser,
                         @Nullable String changeOrigin, List<String> changedFields, String payloadJson,
                         UUID correlationId, InboxStatus status, int attempts, String claimedBy) {

    public InboxClaim {
        changedFields = List.copyOf(changedFields);
    }

    /** Ordering key of CR-02. */
    public String key() {
        return entity + ":" + entityId;
    }
}
