package dev.syncbridge.sync.domain;

import dev.syncbridge.platform.domain.ErrorCode;
import dev.syncbridge.platform.domain.SyncBridgeException;
import java.util.List;
import java.util.stream.Collectors;

/**
 * An inbound change failed validation (docs/12 §5 validation chain). The code of the first violation classifies it
 * ({@code VALIDATION_FAILED}, {@code MAPPING_MISSING} or {@code UNKNOWN_SCHEMA_VERSION}, all {@code PERMANENT}).
 */
public class ValidationException extends SyncBridgeException {

    private final List<Violation> violations;

    public ValidationException(List<Violation> violations) {
        super(violations.isEmpty() ? ErrorCode.VALIDATION_FAILED : violations.getFirst().code(),
                violations.stream().map(Violation::toString).collect(Collectors.joining("; ")));
        this.violations = List.copyOf(violations);
    }

    public static ValidationException of(ErrorCode code, String field, String message) {
        return new ValidationException(List.of(new Violation(code, field, message)));
    }

    public List<Violation> violations() {
        return violations;
    }
}
