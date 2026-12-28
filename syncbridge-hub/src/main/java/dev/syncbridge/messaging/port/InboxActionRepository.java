package dev.syncbridge.messaging.port;

import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** ENT-01 rows as operators act on them (API-09, API-10). */
public interface InboxActionRepository {

    record Row(long id, String source, String entity, String entityId, String eventType, String status,
               @Nullable String lastErrorCode, UUID correlationId) {
    }

    /** {@code SELECT … FOR UPDATE} (level 2). */
    Optional<Row> lock(long id);

    Optional<Row> find(long id);

    /** Earlier events of the key that are still open (they run first). */
    long openBefore(Row row);

    void retry(long id);

    void skip(long id, String note);
}
