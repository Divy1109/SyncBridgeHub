package dev.syncbridge.recon.adapter.persistence;

import dev.syncbridge.platform.api.Page;
import dev.syncbridge.platform.api.PageRequest;
import dev.syncbridge.platform.api.SqlReader;
import dev.syncbridge.platform.api.SqlFilter;
import dev.syncbridge.platform.api.TimelineEntry;
import dev.syncbridge.recon.api.ReconReads;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class JdbcReconReads implements ReconReads {

    private static final String RUN_COLUMNS = """
            id, trigger, scope, since, status, records_compared, diffs_found, diffs_auto_repaired, skipped_in_flight,
            api_calls_used, requested_by, reason, error_code, started_at, completed_at, correlation_id""";

    private final JdbcClient jdbc;
    private final SqlReader reader;

    JdbcReconReads(JdbcClient jdbc, SqlReader reader) {
        this.jdbc = jdbc;
        this.reader = reader;
    }

    @Override
    public Page runs(PageRequest page) {
        SqlFilter w = new SqlFilter().after(page.cursor(), "started_at", "timestamptz", "id", "uuid", true);
        return Page.of(reader.sql("SELECT " + RUN_COLUMNS + " FROM recon.reconciliation_run" + w.where()
                        + " ORDER BY started_at DESC, id DESC LIMIT :lim")
                .params(w.params()).param("lim", page.fetch()).list(), page, "startedAt", "id");
    }

    @Override
    public Optional<Map<String, Object>> run(UUID id) {
        return reader.sql("SELECT " + RUN_COLUMNS + " FROM recon.reconciliation_run WHERE id = :id").param("id", id)
                .optional().map(r -> {
                    Map<String, Object> out = new LinkedHashMap<>(r);
                    out.put("diffsByType", counts(id, "diff_type"));
                    out.put("diffsByStatus", counts(id, "status"));
                    return out;
                });
    }

    private Map<String, Long> counts(UUID run, String column) {
        Map<String, Long> out = new LinkedHashMap<>();
        jdbc.sql("SELECT " + column + " AS k, count(*) AS n FROM recon.reconciliation_diff WHERE run_id = :id "
                        + "GROUP BY " + column + " ORDER BY " + column)
                .param("id", run).query((rs, n) -> out.put(rs.getString("k"), rs.getLong("n"))).list();
        return out;
    }

    @Override
    public Optional<Map<String, Object>> lastRun() {
        return reader.sql("""
                SELECT id AS run_id, status, completed_at, diffs_found FROM recon.reconciliation_run
                 ORDER BY started_at DESC, id DESC LIMIT 1""").optional();
    }

    @Override
    public Optional<Instant> lastSuccessAt() {
        return jdbc.sql("""
                SELECT completed_at FROM recon.reconciliation_run
                 WHERE status = 'COMPLETED' AND completed_at IS NOT NULL ORDER BY completed_at DESC LIMIT 1""")
                .query(Timestamp.class).optional().map(Timestamp::toInstant);
    }

    @Override
    public Optional<Page> diffs(UUID runId, DiffFilter f, PageRequest page) {
        if (jdbc.sql("SELECT 1 FROM recon.reconciliation_run WHERE id = :id").param("id", runId).query(Integer.class)
                .optional().isEmpty()) {
            return Optional.empty();
        }
        SqlFilter w = new SqlFilter().param("run", runId).when(f.status(), "status", "status = :status")
                .when(f.diffType(), "dtype", "diff_type = :dtype").when(f.entity(), "entity", "entity = :entity")
                .after(page.cursor(), "created_at", "timestamptz", "id", "uuid", false);
        return Optional.of(Page.of(reader.sql("""
                        SELECT id, entity, sf_id, erp_id, diff_type, field_group, details, repair_action,
                               auto_repairable, status, repair_ref, actioned_by, actioned_at, verified_at, created_at
                          FROM recon.reconciliation_diff WHERE run_id = :run""" + w.and()
                        + " ORDER BY created_at, id LIMIT :lim")
                .params(w.params()).param("lim", page.fetch()).list(), page, "createdAt", "id"));
    }

    @Override
    public List<TimelineEntry> timeline(String entity, Collection<String> ids, int limit) {
        if (ids.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("""
                SELECT d.id, d.diff_type, d.field_group, d.repair_action, d.status, d.created_at, d.verified_at,
                       r.correlation_id
                  FROM recon.reconciliation_diff d JOIN recon.reconciliation_run r ON r.id = d.run_id
                 WHERE d.entity = :entity AND (d.sf_id = ANY(:ids) OR d.erp_id = ANY(:ids))
                 ORDER BY d.created_at, d.id LIMIT :lim""")
                .param("entity", entity).param("ids", ids.toArray(String[]::new)).param("lim", limit)
                .query((rs, n) -> {
                    Timestamp verified = rs.getTimestamp("verified_at");
                    String group = rs.getString("field_group");
                    return new TimelineEntry((verified == null ? rs.getTimestamp("created_at") : verified).toInstant(),
                            "HUB", "RECON_DIFF", "diff:" + rs.getString("id"), rs.getString("diff_type")
                            + (group == null ? "" : " on " + group) + ", repair " + rs.getString("repair_action"),
                            rs.getString("status"), rs.getString("correlation_id"));
                }).list();
    }
}
