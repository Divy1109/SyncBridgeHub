package dev.syncbridge.platform.domain;

/**
 * Internal, stable error codes of docs/13 §3.2. Each code maps to exactly one {@link ErrorClass}; this enum is the
 * {@code ErrorCatalog} table and is unit-tested ({@code ErrorCatalogTest}).
 */
public enum ErrorCode {
    SF_TIMEOUT(ErrorClass.RETRYABLE),
    SF_5XX(ErrorClass.RETRYABLE),
    SF_LIMIT_EXCEEDED(ErrorClass.RETRYABLE),
    SF_AUTH(ErrorClass.RETRYABLE),
    /** Token mint refused ({@code invalid_grant}, missing key): Setup or configuration, not transient (WF-16). */
    SF_AUTH_CONFIG(ErrorClass.PERMANENT),
    SF_LOCK(ErrorClass.RETRYABLE),
    SF_VALIDATION(ErrorClass.PERMANENT),
    SF_NOT_FOUND(ErrorClass.PERMANENT),
    SF_REPLAY_INVALID(ErrorClass.PERMANENT),
    ERP_TIMEOUT(ErrorClass.RETRYABLE),
    ERP_5XX(ErrorClass.RETRYABLE),
    ERP_429(ErrorClass.RETRYABLE),
    ERP_CIRCUIT_OPEN(ErrorClass.RETRYABLE),
    ERP_OUT_OF_STOCK(ErrorClass.BUSINESS_REJECTED),
    ERP_INVALID_STATE(ErrorClass.BUSINESS_REJECTED),
    ERP_VERSION_MISMATCH(ErrorClass.BUSINESS_REJECTED),
    ERP_ORDER_MISMATCH(ErrorClass.PERMANENT),
    ERP_VALIDATION(ErrorClass.PERMANENT),
    ERP_NOT_FOUND(ErrorClass.PERMANENT),
    DB_LOCK_TIMEOUT(ErrorClass.RETRYABLE),
    DB_SERIALIZATION(ErrorClass.RETRYABLE),
    DB_UNAVAILABLE(ErrorClass.RETRYABLE),
    VALIDATION_FAILED(ErrorClass.PERMANENT),
    MAPPING_MISSING(ErrorClass.PERMANENT),
    UNKNOWN_SCHEMA_VERSION(ErrorClass.PERMANENT),
    DESERIALIZATION_FAILED(ErrorClass.POISON),
    PAYLOAD_TOO_LARGE(ErrorClass.POISON),
    OPTIMISTIC_CONFLICT(ErrorClass.CONFLICT),
    /** An operator action names a record the hub does not hold (API 404). */
    NOT_FOUND(ErrorClass.PERMANENT),
    /** An operator action that the target's state does not allow, e.g. resolving a closed case (API 409). */
    INVALID_STATE(ErrorClass.BUSINESS_REJECTED),
    GOVERNOR_NO_TOKEN(ErrorClass.RETRYABLE),
    RECON_TIME_LIMIT(ErrorClass.PERMANENT),
    INTERNAL(ErrorClass.UNKNOWN);

    private final ErrorClass errorClass;

    ErrorCode(ErrorClass errorClass) {
        this.errorClass = errorClass;
    }

    public ErrorClass errorClass() {
        return errorClass;
    }
}
