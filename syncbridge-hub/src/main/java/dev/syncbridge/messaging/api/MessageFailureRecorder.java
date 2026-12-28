package dev.syncbridge.messaging.api;

import dev.syncbridge.platform.domain.ErrorCode;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * TX-08: appends one ENT-13 row in its own transaction ({@code REQUIRES_NEW}), so the history survives the rollback
 * of the business transaction that failed. Messages are masked and cut to 2,000 characters.
 */
public interface MessageFailureRecorder {

    void record(FailureKind kind, String sourceRef, int attempt, ErrorCode code, @Nullable String message,
                @Nullable String exceptionType, @Nullable UUID correlationId);
}
