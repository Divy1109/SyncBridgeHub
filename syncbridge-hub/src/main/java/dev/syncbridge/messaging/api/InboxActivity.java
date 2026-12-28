package dev.syncbridge.messaging.api;

/** Whether the inbox still holds unapplied events for a record (reconciliation in-flight exclusion, RC-07). */
public interface InboxActivity {

    /** {@code entity} is an ENT-01 entity name; true while a {@code RECEIVED} or {@code NEEDS_FETCH} row exists. */
    boolean pending(String entity, String entityId);
}
