package dev.syncbridge.messaging.api;

/** ENT-01 {@code status} (docs/10 §4). */
public enum InboxStatus {
    RECEIVED, NEEDS_FETCH, PROCESSED, STALE, ECHO, DUPLICATE_BUSINESS_KEY, SKIPPED, QUARANTINED
}
