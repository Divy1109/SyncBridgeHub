package dev.syncbridge.saga.domain;

import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** ENT-10 row with its optimistic {@code version} (CR-06). Changed only through {@link OrderSaga}. */
public record SagaInstance(UUID id, String businessKey, SagaStatus status, @Nullable SagaStep currentStep,
                           boolean pivotPassed, OrderSagaContext context, @Nullable String failureReason,
                           @Nullable String attentionReason, UUID correlationId, long sourceInboxEventId,
                           long version) {

    SagaInstance with(SagaStatus s, @Nullable SagaStep step, boolean pivot, OrderSagaContext ctx,
                      @Nullable String failure, @Nullable String attention) {
        return new SagaInstance(id, businessKey, s, step, pivot, ctx, failure, attention, correlationId,
                sourceInboxEventId, version);
    }
}
