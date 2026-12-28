package dev.syncbridge.saga.adapter.persistence;

import dev.syncbridge.platform.domain.OptimisticConflictException;
import dev.syncbridge.saga.domain.OrderSagaContext;
import dev.syncbridge.saga.domain.SagaInstance;
import dev.syncbridge.saga.domain.SagaStatus;
import dev.syncbridge.saga.domain.SagaStep;
import dev.syncbridge.saga.domain.StepRecord;
import dev.syncbridge.saga.domain.StepStatus;
import dev.syncbridge.saga.port.SagaRepository;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

/** ENT-10/ENT-11 on PostgreSQL. Deadlines are database time. */
@Repository
public class JdbcSagaRepository implements SagaRepository {

    private static final String SAGA_COLUMNS = """
            id, business_key, status, current_step, pivot_passed, context::text AS context, failure_reason,
            attention_reason, correlation_id, source_inbox_event_id, version""";
    private static final String STEP_COLUMNS = "id, saga_id, step, attempt, status, command_id";

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public JdbcSagaRepository(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    public boolean insert(SagaInstance s, Duration stepDeadline) {
        return jdbc.sql("""
                INSERT INTO saga.saga_instance (id, saga_type, business_key, status, current_step, pivot_passed,
                    context, failure_reason, attention_reason, step_deadline_at, correlation_id, source_inbox_event_id)
                VALUES (:id, 'ORDER', :key, :status, :step, :pivot, CAST(:context AS jsonb), :failure, :attention,
                    now() + make_interval(secs => :deadline), :correlation, :inbox)
                ON CONFLICT ON CONSTRAINT ux_saga_business DO NOTHING""")
                .param("id", s.id()).param("key", s.businessKey()).param("status", s.status().name())
                .param("step", s.currentStep() == null ? null : s.currentStep().name())
                .param("pivot", s.pivotPassed()).param("context", json.writeValueAsString(s.context()))
                .param("failure", s.failureReason()).param("attention", s.attentionReason())
                .param("deadline", (double) stepDeadline.toSeconds()).param("correlation", s.correlationId())
                .param("inbox", s.sourceInboxEventId())
                .update() == 1;
    }

    @Override
    public Optional<SagaInstance> lock(UUID sagaId) {
        return jdbc.sql("SELECT " + SAGA_COLUMNS + " FROM saga.saga_instance WHERE id = :id FOR UPDATE")
                .param("id", sagaId).query(this::saga).optional();
    }

    @Override
    public Optional<SagaInstance> find(UUID sagaId) {
        return jdbc.sql("SELECT " + SAGA_COLUMNS + " FROM saga.saga_instance WHERE id = :id")
                .param("id", sagaId).query(this::saga).optional();
    }

    @Override
    public Optional<SagaStatus> statusByBusinessKey(String businessKey) {
        return jdbc.sql("SELECT status FROM saga.saga_instance WHERE saga_type = 'ORDER' AND business_key = :key")
                .param("key", businessKey).query(String.class).optional().map(SagaStatus::valueOf);
    }

    @Override
    public Optional<SagaInstance> findByBusinessKey(String businessKey) {
        return jdbc.sql("SELECT " + SAGA_COLUMNS
                        + " FROM saga.saga_instance WHERE saga_type = 'ORDER' AND business_key = :key")
                .param("key", businessKey).query(this::saga).optional();
    }

    @Override
    public void update(SagaInstance s, Duration stepDeadline) {
        int n = jdbc.sql("""
                UPDATE saga.saga_instance
                   SET status = :status, current_step = :step, pivot_passed = :pivot,
                       context = CAST(:context AS jsonb), failure_reason = :failure, attention_reason = :attention,
                       step_deadline_at = CASE WHEN :status IN ('STARTED', 'RUNNING', 'COMPENSATING')
                                               THEN now() + make_interval(secs => :deadline) END,
                       completed_at = CASE WHEN :status IN ('COMPLETED', 'COMPENSATED') THEN now() END,
                       version = version + 1, updated_at = now()
                 WHERE id = :id AND version = :version""")
                .param("status", s.status().name())
                .param("step", s.currentStep() == null ? null : s.currentStep().name())
                .param("pivot", s.pivotPassed()).param("context", json.writeValueAsString(s.context()))
                .param("failure", s.failureReason()).param("attention", s.attentionReason())
                .param("deadline", (double) stepDeadline.toSeconds())
                .param("id", s.id()).param("version", s.version())
                .update();
        if (n != 1) {
            throw new OptimisticConflictException("saga " + s.id());
        }
    }

    @Override
    public Optional<StepRecord> stepByCommand(UUID commandId) {
        return jdbc.sql("SELECT " + STEP_COLUMNS
                        + " FROM saga.saga_step_log WHERE command_id = :c ORDER BY attempt DESC LIMIT 1")
                .param("c", commandId).query(JdbcSagaRepository::step).optional();
    }

    @Override
    public Optional<StepRecord> latestStep(UUID sagaId, SagaStep step) {
        return jdbc.sql("SELECT " + STEP_COLUMNS
                        + " FROM saga.saga_step_log WHERE saga_id = :saga AND step = :step"
                        + " ORDER BY attempt DESC LIMIT 1")
                .param("saga", sagaId).param("step", step.name()).query(JdbcSagaRepository::step).optional();
    }

    @Override
    public List<UUID> withPendingStep(int limit) {
        return jdbc.sql("""
                SELECT s.id FROM saga.saga_instance s
                 WHERE s.status IN ('STARTED', 'RUNNING', 'COMPENSATING', 'NEEDS_ATTENTION')
                   AND (SELECT l.status FROM saga.saga_step_log l
                         WHERE l.saga_id = s.id AND l.step = s.current_step
                         ORDER BY l.attempt DESC LIMIT 1) = 'PENDING'
                 ORDER BY s.created_at LIMIT :limit""")
                .param("limit", limit).query(UUID.class).list();
    }

    @Override
    public List<UUID> overdue(int limit) {
        return jdbc.sql("""
                SELECT id FROM saga.saga_instance
                 WHERE step_deadline_at < now() AND status IN ('RUNNING', 'COMPENSATING')
                 ORDER BY step_deadline_at LIMIT :limit""")
                .param("limit", limit).query(UUID.class).list();
    }

    @Override
    public boolean isOverdue(UUID sagaId) {
        return jdbc.sql("SELECT coalesce(step_deadline_at < now(), false) FROM saga.saga_instance WHERE id = :id")
                .param("id", sagaId).query(Boolean.class).optional().orElse(false);
    }

    @Override
    public long countByStatus(SagaStatus status) {
        return jdbc.sql("SELECT count(*) FROM saga.saga_instance WHERE status = :s").param("s", status.name())
                .query(Long.class).single();
    }

    @Override
    public Optional<StepRecord> step(UUID sagaId, SagaStep step, int attempt) {
        return jdbc.sql("SELECT " + STEP_COLUMNS
                        + " FROM saga.saga_step_log WHERE saga_id = :saga AND step = :step AND attempt = :attempt")
                .param("saga", sagaId).param("step", step.name()).param("attempt", attempt)
                .query(JdbcSagaRepository::step).optional();
    }

    @Override
    public Optional<StepRecord> lockStep(long stepId) {
        return jdbc.sql("SELECT " + STEP_COLUMNS + " FROM saga.saga_step_log WHERE id = :id FOR UPDATE")
                .param("id", stepId).query(JdbcSagaRepository::step).optional();
    }

    @Override
    public int nextAttempt(UUID sagaId, SagaStep step) {
        return jdbc.sql("""
                SELECT coalesce(max(attempt), 0) + 1 FROM saga.saga_step_log WHERE saga_id = :saga AND step = :step""")
                .param("saga", sagaId).param("step", step.name()).query(Integer.class).single();
    }

    @Override
    public long insertStep(UUID sagaId, SagaStep step, int attempt, StepStatus status, String requestSummaryJson) {
        return jdbc.sql("""
                INSERT INTO saga.saga_step_log (saga_id, step, attempt, status, request_summary, dispatched_at)
                VALUES (:saga, :step, :attempt, :status, CAST(:summary AS jsonb),
                        CASE WHEN :status = 'DISPATCHED' THEN now() END)
                RETURNING id""")
                .param("saga", sagaId).param("step", step.name()).param("attempt", attempt)
                .param("status", status.name()).param("summary", requestSummaryJson)
                .query(Long.class).single();
    }

    @Override
    public void stepDispatched(long stepId, @Nullable UUID commandId) {
        jdbc.sql("""
                UPDATE saga.saga_step_log SET status = 'DISPATCHED', command_id = :c, dispatched_at = now()
                 WHERE id = :id""")
                .param("c", commandId).param("id", stepId).update();
    }

    @Override
    public void stepFinished(long stepId, StepStatus status, @Nullable String resultJson, @Nullable String errorCode,
                             @Nullable String errorDetail) {
        jdbc.sql("""
                UPDATE saga.saga_step_log
                   SET status = :status, result = CAST(:result AS jsonb), error_code = :code,
                       error_detail = left(:detail, 2000),
                       completed_at = CASE WHEN :status IN ('SUCCEEDED', 'FAILED_PERMANENT', 'IGNORED_LATE')
                                           THEN now() END
                 WHERE id = :id""")
                .param("status", status.name()).param("result", resultJson).param("code", errorCode)
                .param("detail", errorDetail).param("id", stepId).update();
    }

    private SagaInstance saga(ResultSet rs, int row) throws SQLException {
        String step = rs.getString("current_step");
        return new SagaInstance(rs.getObject("id", UUID.class), rs.getString("business_key"),
                SagaStatus.valueOf(rs.getString("status")), step == null ? null : SagaStep.valueOf(step),
                rs.getBoolean("pivot_passed"), json.readValue(rs.getString("context"), OrderSagaContext.class),
                rs.getString("failure_reason"), rs.getString("attention_reason"),
                rs.getObject("correlation_id", UUID.class), rs.getLong("source_inbox_event_id"),
                rs.getLong("version"));
    }

    private static StepRecord step(ResultSet rs, int row) throws SQLException {
        return new StepRecord(rs.getLong("id"), rs.getObject("saga_id", UUID.class),
                SagaStep.valueOf(rs.getString("step")), rs.getInt("attempt"),
                StepStatus.valueOf(rs.getString("status")), rs.getObject("command_id", UUID.class));
    }
}
