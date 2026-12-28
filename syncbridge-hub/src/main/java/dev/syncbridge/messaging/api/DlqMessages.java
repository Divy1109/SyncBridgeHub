package dev.syncbridge.messaging.api;

import dev.syncbridge.platform.api.AuditActor;
import dev.syncbridge.platform.api.DryRun;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * Operator actions on ENT-14 (API-17, API-18): one transaction each with the audit row. Errors are
 * {@code ApiProblemException}s ({@code 404}, {@code 409 invalid-state}, {@code 400} for a short reason).
 */
public interface DlqMessages {

    record Replay(UUID id, String status, UUID replayMessageId) {
    }

    /** {@code NEW → REPLAY_REQUESTED} with an outbox row to the original queue: new message ID, original command ID. */
    Replay replay(UUID dlqMessageId, String reason, AuditActor actor, @Nullable UUID requestId);

    /** API-17 dry run (FR-44): the same checks, nothing written. */
    DryRun previewReplay(UUID dlqMessageId);

    /** API-18 dry run. */
    DryRun previewDiscard(UUID dlqMessageId);

    /** {@code NEW → DISCARDED}; reason of 10–500 characters. */
    void discard(UUID dlqMessageId, String reason, AuditActor actor, @Nullable UUID requestId);
}
