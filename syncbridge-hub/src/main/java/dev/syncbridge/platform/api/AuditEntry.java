package dev.syncbridge.platform.api;

import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** An audit event to append (ENT-18). {@code before}/{@code after} are already masked JSON strings or null. */
public record AuditEntry(AuditActor actor, String action, String targetType, String targetId, @Nullable String reason,
                         @Nullable String beforeJson, @Nullable String afterJson, String outcome,
                         @Nullable UUID requestId, @Nullable UUID correlationId) {
}
