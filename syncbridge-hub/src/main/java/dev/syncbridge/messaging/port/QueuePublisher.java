package dev.syncbridge.messaging.port;

import dev.syncbridge.messaging.api.Destination;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** Sends one batch (≤ 10) to a FIFO queue; results per entry, a failed entry does not fail the others. */
public interface QueuePublisher {

    List<Result> send(Destination destination, List<Outgoing> batch);

    /** {@code deduplicationId} is the outbox row ID; attributes follow docs/12 §4.1. */
    record Outgoing(String entryId, String groupId, String deduplicationId, String body, String type,
                    UUID correlationId, UUID commandId) {
    }

    record Result(String entryId, @Nullable String sqsMessageId, @Nullable String error) {

        public boolean ok() {
            return sqsMessageId != null;
        }
    }
}
