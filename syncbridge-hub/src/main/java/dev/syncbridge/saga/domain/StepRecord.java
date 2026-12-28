package dev.syncbridge.saga.domain;

import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** One ENT-11 row: an attempt of a step; {@code commandId} is set for ERP commands once dispatched. */
public record StepRecord(long id, UUID sagaId, SagaStep step, int attempt, StepStatus status,
                         @Nullable UUID commandId) {

    /** {@code saga:<sagaId>:<STEP>:<attempt>}: the envelope's {@code causationRef} and the write origin's ref. */
    public static String ref(UUID sagaId, SagaStep step, int attempt) {
        return "saga:" + sagaId + ":" + step + ":" + attempt;
    }
}
