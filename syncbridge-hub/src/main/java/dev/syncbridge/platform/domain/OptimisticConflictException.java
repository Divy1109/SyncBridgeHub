package dev.syncbridge.platform.domain;

/** A version-checked update matched zero rows (CR-06); retried locally up to three times, then RETRYABLE. */
public class OptimisticConflictException extends SyncBridgeException {

    public OptimisticConflictException(String what) {
        super(ErrorCode.OPTIMISTIC_CONFLICT, "Version conflict on " + what);
    }
}
