package dev.syncbridge.platform.domain;

import org.jspecify.annotations.Nullable;

/** Base of every classified failure (docs/13 §3, docs/18 §5 "exceptions carry an error code"). */
public class SyncBridgeException extends RuntimeException {

    private final ErrorCode code;

    public SyncBridgeException(ErrorCode code, String message) {
        this(code, message, null);
    }

    public SyncBridgeException(ErrorCode code, String message, @Nullable Throwable cause) {
        super(message, cause);
        this.code = code;
    }

    public ErrorCode code() {
        return code;
    }

    public ErrorClass errorClass() {
        return code.errorClass();
    }
}
