package dev.syncbridge.saga.port;

import dev.syncbridge.saga.domain.SagaInstance;
import dev.syncbridge.saga.domain.SagaStatus;
import dev.syncbridge.saga.domain.SagaStep;
import dev.syncbridge.saga.domain.StepRecord;
import dev.syncbridge.saga.domain.StepStatus;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** ENT-10 and ENT-11. Saga rows are lock level 6, step rows level 7 (docs/13 §2.2). */
public interface SagaRepository {

    /** Inserts the saga with its step deadline; {@code false} if a saga already has this business key (BR-01). */
    boolean insert(SagaInstance saga, Duration stepDeadline);

    /** {@code SELECT … FOR UPDATE} (level 6). */
    Optional<SagaInstance> lock(UUID sagaId);

    /** Without a lock (dry runs). */
    Optional<SagaInstance> find(UUID sagaId);

    Optional<SagaInstance> findByBusinessKey(String businessKey);

    /** The order saga's status only, without reading its context (no lock). */
    Optional<SagaStatus> statusByBusinessKey(String businessKey);

    /**
     * Version-checked update (CR-06): {@code version + 1}, step deadline renewed while the saga is active and cleared
     * otherwise; throws {@code OptimisticConflictException} when {@code saga.version()} is no longer current.
     */
    void update(SagaInstance saga, Duration stepDeadline);

    /** The latest attempt that carries this command ID (an operator retry re-sends the same ID). */
    Optional<StepRecord> stepByCommand(UUID commandId);

    /** The latest attempt of a step. */
    Optional<StepRecord> latestStep(UUID sagaId, SagaStep step);

    /** Active sagas whose current step's latest attempt is {@code PENDING} (recorded while {@code order-saga} paused). */
    List<UUID> withPendingStep(int limit);

    /** Active sagas ({@code RUNNING}, {@code COMPENSATING}) past their step deadline (database time), oldest first. */
    List<UUID> overdue(int limit);

    /** Whether this saga's step deadline has passed (database time). */
    boolean isOverdue(UUID sagaId);

    long countByStatus(SagaStatus status);

    Optional<StepRecord> step(UUID sagaId, SagaStep step, int attempt);

    /** {@code SELECT … FOR UPDATE} (level 7). */
    Optional<StepRecord> lockStep(long stepId);

    int nextAttempt(UUID sagaId, SagaStep step);

    long insertStep(UUID sagaId, SagaStep step, int attempt, StepStatus status, String requestSummaryJson);

    /** {@code DISPATCHED}; {@code commandId} is null for a Salesforce-write step. */
    void stepDispatched(long stepId, @Nullable UUID commandId);

    void stepFinished(long stepId, StepStatus status, @Nullable String resultJson, @Nullable String errorCode,
                      @Nullable String errorDetail);
}
