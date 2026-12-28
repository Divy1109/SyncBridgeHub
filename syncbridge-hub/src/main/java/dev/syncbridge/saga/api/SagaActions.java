package dev.syncbridge.saga.api;

import dev.syncbridge.platform.api.AuditActor;
import dev.syncbridge.platform.api.DryRun;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** Operator actions on order sagas (API-13, API-14); each joins the caller's transaction and audits. */
public interface SagaActions {

    /** API-13: the current step again with its original command ID. */
    void retryStep(UUID sagaId, String reason, long expectedVersion, AuditActor actor);

    /** API-14: compensations of completed steps in reverse, before the pivot only. */
    void compensate(UUID sagaId, String reason, long expectedVersion, AuditActor actor);

    DryRun previewRetry(UUID sagaId, @Nullable Long expectedVersion);

    DryRun previewCompensation(UUID sagaId, @Nullable Long expectedVersion);
}
