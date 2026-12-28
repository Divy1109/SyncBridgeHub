package dev.syncbridge.messaging.api;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * An event to store in the inbox (ENT-01). {@code initialStatus} is {@code RECEIVED}, {@code NEEDS_FETCH} (CDC gap
 * events) or {@code QUARANTINED} (undecodable, {@code POISON}); {@code entity} is one of the ENT-01 entity names.
 */
public record NewInboxEvent(
        InboxSource source,
        String eventId,
        @Nullable String channel,
        byte @Nullable [] replayId,
        String entity,
        String entityId,
        String eventType,
        @Nullable Instant sourceTimestamp,
        @Nullable String sourceVersion,
        @Nullable String commitUser,
        @Nullable String changeOrigin,
        @Nullable List<String> changedFields,
        @Nullable String schemaId,
        String payloadJson,
        UUID correlationId,
        InboxStatus initialStatus,
        @Nullable String lastErrorCode,
        @Nullable String outcomeNote) {
}
