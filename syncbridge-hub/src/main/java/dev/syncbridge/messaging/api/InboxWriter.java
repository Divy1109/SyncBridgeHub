package dev.syncbridge.messaging.api;

import java.util.List;

/**
 * Stores received events exactly once (INV-02, ADR-0007). Must run inside the caller's transaction (TX-01): the
 * caller commits the inbox rows together with its own progress (checkpoint).
 */
public interface InboxWriter {

    /** Inserts each event unless {@code (source, event_id)} exists; repeats are recorded in ENT-20 (FR-43). */
    Result store(List<NewInboxEvent> events);

    record Result(int inserted, int duplicates) {
    }
}
