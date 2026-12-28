package dev.syncbridge.erp.application;

import dev.syncbridge.erp.api.ErpCommandType;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;

/** A parsed QUE-01 envelope (docs/12 §4.2). */
public record ErpCommand(UUID commandId, UUID messageId, ErpCommandType type, int schemaVersion,
                         @Nullable UUID correlationId, @Nullable String causationRef, @Nullable UUID replayOf,
                         String aggregateId, JsonNode payload) {
}
