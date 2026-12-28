package dev.syncbridge.platform.api;

import dev.syncbridge.platform.domain.FlowId;
import java.time.Instant;
import org.jspecify.annotations.Nullable;

/** One row of ENT-17. */
public record FlowState(FlowId flow, boolean running, @Nullable String reason, String changedBy, Instant changedAt,
                        long version) {
}
