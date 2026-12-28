package dev.syncbridge.platform.api;

import java.util.Optional;
import java.util.UUID;

/**
 * The {@code Idempotency-Key} of the ops-api mutation being performed on this thread, recorded as the audit
 * {@code request_id} (ENT-18) of every audit row the mutation writes. Set and cleared by the ops layer.
 */
public final class RequestIdContext {

    private static final ThreadLocal<UUID> CURRENT = new ThreadLocal<>();

    private RequestIdContext() {
    }

    public static Optional<UUID> current() {
        return Optional.ofNullable(CURRENT.get());
    }

    public static CorrelationContext.Scope open(UUID requestId) {
        UUID previous = CURRENT.get();
        CURRENT.set(requestId);
        return () -> {
            if (previous == null) {
                CURRENT.remove();
            } else {
                CURRENT.set(previous);
            }
        };
    }
}
