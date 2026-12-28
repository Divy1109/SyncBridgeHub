package dev.syncbridge.sfwriter.api;

import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** The end of one write request for one requester (TX-07); {@code fields} are the values that were sent. */
public record SfWriteOutcome(long requestId, String sobject, String recordKey, Map<String, @Nullable Object> fields,
                             WriteOrigin origin, Status status, @Nullable String errorCode,
                             @Nullable String errorMessage, UUID correlationId) {

    public enum Status {
        SUCCEEDED, FAILED
    }
}
