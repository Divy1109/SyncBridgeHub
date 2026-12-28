package dev.syncbridge.messaging.port;

import dev.syncbridge.messaging.api.NewInboxEvent;

/** ENT-01 and ENT-20 persistence. */
public interface InboxRepository {

    /** {@code INSERT … ON CONFLICT DO NOTHING}; true when the row was inserted. */
    boolean insertIfAbsent(NewInboxEvent event, byte[] payloadHash);

    /** ENT-20 row for a delivery that was already stored. */
    void recordDuplicate(NewInboxEvent event);

    /** True when a row for the record waits to be applied ({@code RECEIVED} or {@code NEEDS_FETCH}). */
    boolean hasOpen(String entity, String entityId);
}
