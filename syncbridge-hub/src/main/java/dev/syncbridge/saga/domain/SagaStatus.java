package dev.syncbridge.saga.domain;

/** ENT-10 {@code status} (docs/13 §4.1). */
public enum SagaStatus {
    STARTED, RUNNING, COMPENSATING, COMPLETED, COMPENSATED, NEEDS_ATTENTION;

    public boolean isTerminal() {
        return this == COMPLETED || this == COMPENSATED;
    }
}
