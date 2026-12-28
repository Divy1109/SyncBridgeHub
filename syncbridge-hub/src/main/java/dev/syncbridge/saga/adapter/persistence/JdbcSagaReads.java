package dev.syncbridge.saga.adapter.persistence;

import dev.syncbridge.platform.api.Page;
import dev.syncbridge.platform.api.PageRequest;
import dev.syncbridge.platform.api.SqlReader;
import dev.syncbridge.platform.api.SqlFilter;
import dev.syncbridge.platform.api.TimelineEntry;
import dev.syncbridge.saga.api.SagaReads;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class JdbcSagaReads implements SagaReads {

    private static final String COLUMNS = """
            id, saga_type, business_key, status, current_step, pivot_passed,
            coalesce(attention_reason, failure_reason) AS failure_reason, step_deadline_at, started_at, updated_at,
            completed_at, correlation_id, version""";
    private static final String STUCK = "(status = 'NEEDS_ATTENTION' OR (status IN ('STARTED','RUNNING','COMPENSATING') "
            + "AND step_deadline_at < now()))";

    private final JdbcClient jdbc;
    private final SqlReader reader;

    JdbcSagaReads(JdbcClient jdbc, SqlReader reader) {
        this.jdbc = jdbc;
        this.reader = reader;
    }

    @Override
    public Page sagas(SagaFilter f, PageRequest page) {
        SqlFilter w = new SqlFilter().when(f.status(), "status", "status = :status")
                .when(Boolean.TRUE.equals(f.stuck()), STUCK).when(Boolean.FALSE.equals(f.stuck()), "NOT " + STUCK)
                .when(f.businessKey(), "bk", "business_key = :bk").when(f.correlationId(), "corr", "correlation_id = :corr")
                .when(ts(f.from()), "from", "updated_at >= :from").when(ts(f.to()), "to", "updated_at < :to")
                .after(page.cursor(), "updated_at", "timestamptz", "id", "uuid", true);
        List<Map<String, Object>> list = reader.sql("SELECT " + COLUMNS + " FROM saga.saga_instance" + w.where()
                        + " ORDER BY updated_at DESC, id DESC LIMIT :lim")
                .params(w.params()).param("lim", page.fetch()).list();
        return Page.of(list, page, "updatedAt", "id");
    }

    @Override
    public Optional<Map<String, Object>> saga(UUID id) {
        return reader.sql("SELECT " + COLUMNS + ", context FROM saga.saga_instance WHERE id = :id").param("id", id)
                .optional().map(s -> {
                    Map<String, Object> out = new LinkedHashMap<>(s);
                    out.put("steps", reader.sql("""
                            SELECT step, attempt, status, command_id, error_code, error_detail, dispatched_at,
                                   completed_at
                              FROM saga.saga_step_log WHERE saga_id = :id ORDER BY id""")
                            .param("id", id).list());
                    return out;
                });
    }

    @Override
    public Map<String, Object> counts() {
        return reader.sql("""
                SELECT count(*) FILTER (WHERE status IN ('STARTED','RUNNING','COMPENSATING')) AS running,
                       count(*) FILTER (WHERE status IN ('STARTED','RUNNING','COMPENSATING')
                                          AND step_deadline_at < now()) AS stuck,
                       count(*) FILTER (WHERE status = 'NEEDS_ATTENTION') AS needs_attention
                  FROM saga.saga_instance
                 WHERE status IN ('STARTED','RUNNING','COMPENSATING','NEEDS_ATTENTION')""").single();
    }

    @Override
    public List<TimelineEntry> timeline(Collection<String> keys, Collection<UUID> correlationIds, int limit) {
        if (keys.isEmpty() && correlationIds.isEmpty()) {
            return List.of();
        }
        List<TimelineEntry> out = new ArrayList<>();
        jdbc.sql("""
                SELECT s.id, s.business_key, s.status, s.started_at, s.completed_at, s.correlation_id,
                       s.context -> 'lines' AS lines, l.step, l.attempt, l.status AS step_status, l.error_code,
                       l.dispatched_at, l.completed_at AS step_completed_at, l.created_at AS step_created_at
                  FROM saga.saga_instance s LEFT JOIN saga.saga_step_log l ON l.saga_id = s.id
                 WHERE s.business_key = ANY(:keys) OR s.correlation_id = ANY(:corrs)
                 ORDER BY s.started_at, l.id LIMIT :lim""")
                .param("keys", keys.toArray(String[]::new)).param("corrs", correlationIds.toArray(UUID[]::new))
                .param("lim", limit)
                .query((rs, n) -> {
                    String id = rs.getString("id");
                    String corr = rs.getString("correlation_id");
                    if (out.stream().noneMatch(e -> e.ref().equals("saga:" + id))) {
                        out.add(new TimelineEntry(rs.getTimestamp("started_at").toInstant(), "HUB", "SAGA_STARTED",
                                "saga:" + id, "Order saga for " + rs.getString("business_key"), "STARTED", corr));
                        Timestamp done = rs.getTimestamp("completed_at");
                        if (done != null) {
                            out.add(new TimelineEntry(done.toInstant(), "HUB", "SAGA_FINISHED", "saga:" + id + ":end",
                                    "Order saga " + rs.getString("status").toLowerCase(), rs.getString("status"), corr));
                        }
                    }
                    String step = rs.getString("step");
                    if (step != null) {
                        Timestamp at = first(rs.getTimestamp("step_completed_at"), rs.getTimestamp("dispatched_at"),
                                rs.getTimestamp("step_created_at"));
                        String error = rs.getString("error_code");
                        out.add(new TimelineEntry(at.toInstant(), "ERP", "SAGA_STEP",
                                "step:" + id + ":" + step + ":" + rs.getInt("attempt"),
                                step + " attempt " + rs.getInt("attempt") + (error == null ? "" : ": " + error),
                                rs.getString("step_status"), corr));
                    }
                    return n;
                }).list();
        return out;
    }

    private static Timestamp first(@Nullable Timestamp... ts) {
        for (Timestamp t : ts) {
            if (t != null) {
                return t;
            }
        }
        throw new IllegalStateException("step without a time");
    }

    private static @Nullable Timestamp ts(@Nullable Instant i) {
        return i == null ? null : Timestamp.from(i);
    }
}
