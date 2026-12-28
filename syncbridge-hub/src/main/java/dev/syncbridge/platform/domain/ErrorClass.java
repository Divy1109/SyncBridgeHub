package dev.syncbridge.platform.domain;

/** Error classes of docs/13 §3.1; each decides how the owning mechanism retries. */
public enum ErrorClass {
    RETRYABLE,
    PERMANENT,
    BUSINESS_REJECTED,
    POISON,
    CONFLICT,
    UNKNOWN;

    /** Value stored in {@code messaging.message_failure.error_class}, which keeps only three classes. */
    public String storedClass() {
        return switch (this) {
            case PERMANENT, BUSINESS_REJECTED -> "PERMANENT";
            case POISON -> "POISON";
            case RETRYABLE, CONFLICT, UNKNOWN -> "RETRYABLE";
        };
    }

    public boolean retryable() {
        return this == RETRYABLE || this == CONFLICT || this == UNKNOWN;
    }
}
