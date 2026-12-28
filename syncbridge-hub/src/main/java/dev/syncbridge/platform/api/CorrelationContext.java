package dev.syncbridge.platform.api;

import java.util.Optional;
import java.util.UUID;
import org.slf4j.MDC;

/**
 * Correlation ID of the current unit of work, kept in the SLF4J MDC so every log line carries it (ADR-0014). Set by
 * the HTTP filter, the inbox processor and the SQS consumers; always cleared in a {@code finally} block.
 */
public final class CorrelationContext {

    public static final String MDC_KEY = "correlationId";
    public static final String HEADER = "X-Correlation-Id";

    private CorrelationContext() {
    }

    public static Optional<UUID> current() {
        String v = MDC.get(MDC_KEY);
        return v == null ? Optional.empty() : Optional.of(UUID.fromString(v));
    }

    public static Scope open(UUID correlationId) {
        String previous = MDC.get(MDC_KEY);
        MDC.put(MDC_KEY, correlationId.toString());
        return () -> {
            if (previous == null) {
                MDC.remove(MDC_KEY);
            } else {
                MDC.put(MDC_KEY, previous);
            }
        };
    }

    /** Restores the previous correlation ID when closed. */
    public interface Scope extends AutoCloseable {
        @Override
        void close();
    }
}
