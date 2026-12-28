package dev.syncbridge.messaging.api;

import java.util.Objects;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * A message to publish after the current transaction commits (docs/12 §4.2). {@code payloadJson} is the type-specific
 * part (§4.3); the appender wraps it in the envelope. {@code commandId} is null for a new command (it then equals the
 * message ID) and the original command ID for a DLQ replay, which also sets {@code replayOf}.
 */
public record OutboxMessage(Destination destination, String type, String groupId, String aggregateType,
                            String aggregateId, String payloadJson, UUID correlationId, @Nullable String causationRef,
                            @Nullable UUID commandId, @Nullable UUID replayOf) {

    public OutboxMessage {
        Objects.requireNonNull(destination);
        if (type.isBlank() || groupId.isBlank() || aggregateId.isBlank()) {
            throw new IllegalArgumentException("type, group and aggregate are required");
        }
    }

    public static OutboxMessage command(String type, String groupId, String aggregateType, String aggregateId,
                                        String payloadJson, UUID correlationId, @Nullable String causationRef) {
        return new OutboxMessage(Destination.ERP_COMMANDS, type, groupId, aggregateType, aggregateId, payloadJson,
                correlationId, causationRef, null, null);
    }
}
