package dev.syncbridge.ingest.port;

import org.jspecify.annotations.Nullable;

/**
 * One event of a change stream. {@code payloadJson} is the Avro record rendered as JSON (CDC events contain
 * {@code ChangeEventHeader}); when the payload cannot be decoded it is null, {@code decodeError} says why, and the
 * event is still delivered so its position is kept and it can be quarantined as {@code POISON} (docs/13 §3.1).
 */
public record StreamEvent(String channel, String eventId, ReplayId replayId, String schemaId,
                          @Nullable String payloadJson, @Nullable String decodeError) {

    public boolean decoded() {
        return payloadJson != null;
    }
}
