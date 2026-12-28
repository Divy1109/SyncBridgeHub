package dev.syncbridge.messaging.port;

import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** ENT-13, append-only. */
public interface MessageFailureRepository {

    void insert(String kind, String sourceRef, int attempt, String errorClass, String errorCode,
                @Nullable String message, @Nullable String exceptionType, @Nullable UUID correlationId);
}
