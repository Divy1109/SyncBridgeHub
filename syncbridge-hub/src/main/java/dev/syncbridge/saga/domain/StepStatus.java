package dev.syncbridge.saga.domain;

/** ENT-11 {@code status}. A step in a final status never changes again; a duplicate outcome for it is ignored. */
public enum StepStatus {
    PENDING, DISPATCHED, SUCCEEDED, FAILED_RETRYABLE, FAILED_PERMANENT, IGNORED_LATE;

    public boolean isFinal() {
        return this == SUCCEEDED || this == FAILED_PERMANENT || this == IGNORED_LATE;
    }
}
