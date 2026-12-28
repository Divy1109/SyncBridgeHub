package dev.syncbridge.messaging.port;

import dev.syncbridge.messaging.api.Destination;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** ENT-12 SQL: insert, TX-04 head-of-group claim, and delivery bookkeeping. Every time comes from the database. */
public interface OutboxRepository {

    long insert(UUID messageId, UUID commandId, Destination destination, String type, String groupId,
                String aggregateType, String aggregateId, String envelopeJson, UUID correlationId,
                @Nullable String causationRef);

    List<ClaimedOutbox> claimHeads(int max, Duration lease, String workerId);

    boolean markPublished(long id, String workerId, String sqsMessageId);

    boolean markFailed(long id, String workerId, String error, Duration retryIn);

    record ClaimedOutbox(long id, UUID messageId, UUID commandId, Destination destination, String type,
                         String groupId, String body, UUID correlationId, int attempts, String claimedBy) {
    }
}
