package dev.syncbridge.platform.api;

import java.util.Map;
import org.jspecify.annotations.Nullable;

/**
 * An ops-api outcome that maps to an RFC 9457 problem with a stable code (docs/11 §2.9), e.g.
 * {@code new ApiProblemException(409, "invalid-state", "...")}. Thrown by application services; translated once by
 * the platform's {@code ApiExceptionHandler}.
 */
public class ApiProblemException extends RuntimeException {

    private final int status;
    private final String code;
    private final Map<String, Object> properties;

    public ApiProblemException(int status, String code, String detail) {
        this(status, code, detail, Map.of());
    }

    public ApiProblemException(int status, String code, String detail, Map<String, Object> properties) {
        super(detail);
        this.status = status;
        this.code = code;
        this.properties = Map.copyOf(properties);
    }

    public int status() {
        return status;
    }

    public String code() {
        return code;
    }

    public Map<String, Object> properties() {
        return properties;
    }

    public static ApiProblemException notFound(String what) {
        return new ApiProblemException(404, "not-found", what + " not found");
    }

    public static ApiProblemException invalidState(String detail) {
        return new ApiProblemException(409, "invalid-state", detail);
    }

    public static ApiProblemException conflictChanged(String detail, @Nullable Long currentVersion) {
        return currentVersion == null ? new ApiProblemException(409, "conflict-changed", detail)
                : new ApiProblemException(409, "conflict-changed", detail, Map.of("currentVersion", currentVersion));
    }
}
