package dev.syncbridge.mockerp.service;

import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * Per-request correlation ID and hub command ID ({@code Idempotency-Key}), so emitted events can say what caused them
 * (docs/12 §2.5 step 4: {@code causedBy.commandId}). Set by a servlet filter, cleared after the request.
 */
public final class RequestContext {

    public record Values(UUID correlationId, @Nullable UUID commandId) {
    }

    private static final ThreadLocal<Values> CURRENT = new ThreadLocal<>();

    private RequestContext() {
    }

    public static void set(Values v) {
        CURRENT.set(v);
    }

    public static void clear() {
        CURRENT.remove();
    }

    public static Values current() {
        Values v = CURRENT.get();
        return v != null ? v : new Values(UUID.randomUUID(), null);
    }
}
