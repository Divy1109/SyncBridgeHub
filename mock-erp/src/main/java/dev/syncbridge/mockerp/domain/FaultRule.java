package dev.syncbridge.mockerp.domain;

import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** ERP-10. {@code remainingCount} null = unlimited; {@code seed} null = non-deterministic. */
public record FaultRule(UUID id, String endpointPattern, String httpMethod, FaultType faultType, double probability,
                        int delayMs, @Nullable Integer remainingCount, @Nullable Long seed, boolean active,
                        Instant createdAt, @Nullable Instant expiresAt) {
}
