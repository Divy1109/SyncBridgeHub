package dev.syncbridge.ingest.adapter.persistence;

import dev.syncbridge.ingest.domain.BackfillRun;
import dev.syncbridge.ingest.port.BackfillRunRepository;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** ENT-04 on PostgreSQL; leases and timestamps in database time. */
@Repository
class JdbcBackfillRunRepository implements BackfillRunRepository {

    private static final String COLUMNS = """
            id, trigger, entity, window_start, window_end, method, bulk_job_id, next_cursor, status, records_found,
            records_enqueued, api_calls_used, requested_by, reason, error_code, correlation_id""";

    private final JdbcClient jdbc;

    JdbcBackfillRunRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<BackfillRun> insertPending(BackfillRun r) {
        return jdbc.sql("""
                        INSERT INTO ingest.backfill_run (id, trigger, entity, window_start, window_end, status,
                                                         requested_by, reason, correlation_id)
                        VALUES (:id, :trigger, :entity, :start, :end, 'PENDING', :by, :reason, :corr)
                        ON CONFLICT (entity) WHERE status IN ('PENDING', 'RUNNING') DO NOTHING
                        RETURNING\s""" + COLUMNS)
                .param("id", r.id()).param("trigger", r.trigger().name()).param("entity", r.entity())
                .param("start", ts(r.windowStart())).param("end", ts(r.windowEnd()))
                .param("by", r.requestedBy()).param("reason", r.reason()).param("corr", r.correlationId())
                .query(JdbcBackfillRunRepository::map).optional();
    }

    @Override
    public Optional<BackfillRun> activeFor(String entity) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM ingest.backfill_run WHERE entity = :e"
                        + " AND status IN ('PENDING', 'RUNNING')")
                .param("e", entity).query(JdbcBackfillRunRepository::map).optional();
    }

    @Override
    public Optional<BackfillRun> find(UUID id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM ingest.backfill_run WHERE id = :id").param("id", id)
                .query(JdbcBackfillRunRepository::map).optional();
    }

    @Override
    public List<BackfillRun> recent(int limit) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM ingest.backfill_run ORDER BY created_at DESC LIMIT :n")
                .param("n", limit).query(JdbcBackfillRunRepository::map).list();
    }

    @Override
    public Optional<BackfillRun> claim(String worker, Duration lease) {
        return jdbc.sql("""
                        UPDATE ingest.backfill_run r
                           SET status = 'RUNNING', claimed_by = :worker, updated_at = now(),
                               lease_until = now() + make_interval(secs => :lease),
                               started_at = coalesce(r.started_at, now())
                         WHERE r.id = (SELECT id FROM ingest.backfill_run
                                        WHERE status = 'PENDING'
                                           OR (status = 'RUNNING' AND lease_until < now())
                                        ORDER BY created_at LIMIT 1 FOR UPDATE SKIP LOCKED)
                        RETURNING\s""" + COLUMNS)
                .param("worker", worker).param("lease", seconds(lease))
                .query(JdbcBackfillRunRepository::map).optional();
    }

    @Override
    public boolean begin(UUID id, String worker, BackfillRun.Method method, int found, @Nullable String bulkJobId,
                         int apiCalls, Duration lease) {
        return jdbc.sql("""
                        UPDATE ingest.backfill_run
                           SET method = :method, records_found = :found, bulk_job_id = :job, api_calls_used = :calls,
                               lease_until = now() + make_interval(secs => :lease), updated_at = now()
                         WHERE id = :id AND claimed_by = :worker AND status = 'RUNNING'""")
                .param("id", id).param("worker", worker).param("method", method.name()).param("found", found)
                .param("job", bulkJobId).param("calls", apiCalls).param("lease", seconds(lease)).update() == 1;
    }

    @Override
    public boolean progress(UUID id, String worker, int enqueued, int apiCalls, @Nullable String nextCursor,
                            Duration lease) {
        return jdbc.sql("""
                        UPDATE ingest.backfill_run
                           SET records_enqueued = records_enqueued + :n, api_calls_used = :calls,
                               next_cursor = :next, lease_until = now() + make_interval(secs => :lease),
                               updated_at = now()
                         WHERE id = :id AND claimed_by = :worker AND status = 'RUNNING'""")
                .param("id", id).param("worker", worker).param("n", enqueued).param("calls", apiCalls)
                .param("next", nextCursor).param("lease", seconds(lease)).update() == 1;
    }

    @Override
    public boolean finish(UUID id, String worker, BackfillRun.Status status, @Nullable String errorCode,
                          int apiCalls) {
        return jdbc.sql("""
                        UPDATE ingest.backfill_run
                           SET status = :status, error_code = :code, api_calls_used = :calls, completed_at = now(),
                               claimed_by = NULL, lease_until = NULL, next_cursor = NULL, updated_at = now()
                         WHERE id = :id AND claimed_by = :worker AND status = 'RUNNING'""")
                .param("id", id).param("worker", worker).param("status", status.name()).param("code", errorCode)
                .param("calls", apiCalls).update() == 1;
    }

    private static double seconds(Duration d) {
        return d.toMillis() / 1000.0;
    }

    private static OffsetDateTime ts(java.time.Instant i) {
        return i.atOffset(java.time.ZoneOffset.UTC);
    }

    private static BackfillRun map(ResultSet rs, int row) throws SQLException {
        String method = rs.getString("method");
        return new BackfillRun(rs.getObject("id", UUID.class), BackfillRun.Trigger.valueOf(rs.getString("trigger")),
                rs.getString("entity"), rs.getObject("window_start", OffsetDateTime.class).toInstant(),
                rs.getObject("window_end", OffsetDateTime.class).toInstant(),
                method == null ? null : BackfillRun.Method.valueOf(method), rs.getString("bulk_job_id"),
                rs.getString("next_cursor"), BackfillRun.Status.valueOf(rs.getString("status")),
                rs.getInt("records_found"), rs.getInt("records_enqueued"), rs.getInt("api_calls_used"),
                rs.getString("requested_by"), rs.getString("reason"), rs.getString("error_code"),
                rs.getObject("correlation_id", UUID.class));
    }
}
