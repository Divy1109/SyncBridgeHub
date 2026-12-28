package dev.syncbridge.sync.domain;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** What the sync core needs of an inbox row (ENT-01) to transform it. {@code source} is the ENT-01 source name. */
public record InboundEvent(String source, String entity, String entityId, String eventType, String payloadJson,
                           UUID correlationId, @Nullable Instant sourceTimestamp, @Nullable String commitUser,
                           @Nullable String changeOrigin, List<String> changedFields) {

    public InboundEvent {
        changedFields = List.copyOf(changedFields);
    }
}
