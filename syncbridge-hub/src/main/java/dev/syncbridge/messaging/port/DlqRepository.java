package dev.syncbridge.messaging.port;

import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** ENT-14 {@code messaging.dlq_message}. */
public interface DlqRepository {

    record NewDlqMessage(UUID id, String queueName, String sqsMessageId, @Nullable String groupId,
                         @Nullable String deduplicationId, @Nullable String messageType, @Nullable UUID commandId,
                         String bodyJson, String attributesJson, @Nullable String lastFailureCode,
                         @Nullable UUID correlationId) {
    }

    record DlqRow(UUID id, String queueName, @Nullable String groupId, @Nullable String messageType,
                  @Nullable UUID commandId, String bodyJson, String status, long version,
                  @Nullable UUID correlationId) {
    }

    /** Inserts unless {@code (queue_name, sqs_message_id)} exists; false for a repeat. */
    boolean insert(NewDlqMessage m);

    /** {@code SELECT … FOR UPDATE} (level 3). */
    Optional<DlqRow> lock(UUID id);

    /** Without a lock, for dry runs. */
    Optional<DlqRow> find(UUID id);

    void action(UUID id, String status, @Nullable UUID replayMessageId, @Nullable String actor,
                @Nullable String reason);

    void finish(UUID id, String status, @Nullable String outcomeCode);

    /** The latest ENT-13 error code recorded for a command or event reference, if any. */
    Optional<String> lastFailureCode(String sourceRef);

    /** {@code NEW} and {@code REPLAY_REQUESTED} rows: the open DLQ backlog. */
    long countOpen();
}
