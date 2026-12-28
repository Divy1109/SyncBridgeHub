package dev.syncbridge.sync.adapter.persistence;

import dev.syncbridge.platform.api.Page;
import dev.syncbridge.platform.api.PageRequest;
import dev.syncbridge.platform.api.SqlReader;
import dev.syncbridge.platform.api.SqlFilter;
import dev.syncbridge.platform.api.TimelineEntry;
import dev.syncbridge.sync.api.SyncReads;
import java.sql.Timestamp;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class JdbcSyncReads implements SyncReads {

    private static final String RECORD_COLUMNS = """
            r.id, r.entity, r.sf_id, r.erp_id, r.status, r.last_synced_at, r.version, r.updated_at,
            r.last_correlation_id AS correlation_id,
            (SELECT count(*) FROM sync.conflict_case c WHERE c.sync_record_id = r.id AND c.status = 'OPEN')
              AS open_conflicts""";
    private static final String CONFLICT_COLUMNS = """
            id, case_type, status, entity, field_group, sync_record_id, strategy_applied,
            CASE WHEN sf_source_ts IS NULL OR erp_source_ts IS NULL THEN NULL
                 ELSE abs(extract(epoch FROM sf_source_ts - erp_source_ts) * 1000)::bigint END AS skew_ms,
            version, created_at, updated_at, resolution, resolved_by, resolved_at, correlation_id""";

    private final JdbcClient jdbc;
    private final SqlReader reader;

    JdbcSyncReads(JdbcClient jdbc, SqlReader reader) {
        this.jdbc = jdbc;
        this.reader = reader;
    }

    @Override
    public Page records(RecordFilter f, PageRequest page) {
        SqlFilter w = new SqlFilter().when(f.entity(), "entity", "r.entity = :entity")
                .when(f.sfId(), "sf", "r.sf_id = :sf").when(f.erpId(), "erp", "r.erp_id = :erp")
                .when(f.status(), "status", "r.status = :status")
                .when(f.correlationId(), "corr",
                        "(r.last_correlation_id = :corr OR r.sf_id = ANY(:ids) OR r.erp_id = ANY(:ids))")
                .when(Boolean.TRUE.equals(f.hasOpenConflict()), "EXISTS (SELECT 1 FROM sync.conflict_case c "
                        + "WHERE c.sync_record_id = r.id AND c.status = 'OPEN')")
                .when(Boolean.FALSE.equals(f.hasOpenConflict()), "NOT EXISTS (SELECT 1 FROM sync.conflict_case c "
                        + "WHERE c.sync_record_id = r.id AND c.status = 'OPEN')")
                .after(page.cursor(), "r.updated_at", "timestamptz", "r.id", "uuid", true);
        if (f.correlationId() != null) {
            w.param("ids", f.ids() == null ? new String[0] : f.ids().toArray(String[]::new));
        }
        List<Map<String, Object>> list = reader.sql("SELECT " + RECORD_COLUMNS + " FROM sync.sync_record r" + w.where()
                        + " ORDER BY r.updated_at DESC, r.id DESC LIMIT :lim")
                .params(w.params()).param("lim", page.fetch()).list();
        return Page.of(list, page, "updatedAt", "id");
    }

    @Override
    @SuppressWarnings("unchecked")
    public Optional<Map<String, Object>> record(UUID id) {
        return reader.sql("SELECT " + RECORD_COLUMNS + ", r.group_state FROM sync.sync_record r WHERE r.id = :id")
                .param("id", id).optional().map(r -> {
                    Map<String, Object> out = new LinkedHashMap<>(r);
                    Map<String, Object> state = (Map<String, Object>) out.remove("groupState");
                    Map<String, Map<String, Object>> policies = new LinkedHashMap<>();
                    for (Map<String, Object> p : fieldPolicies()) {
                        if (r.get("entity").equals(p.get("entity"))) {
                            policies.put((String) p.get("fieldGroup"), p);
                        }
                    }
                    Map<String, Object> groups = new LinkedHashMap<>();
                    policies.forEach((group, policy) -> {
                        Map<String, Object> g = state == null ? null : (Map<String, Object>) state.get(group);
                        Map<String, Object> view = new LinkedHashMap<>();
                        view.put("policy", policy.get("strategy"));
                        view.put("base", g == null ? null : g.get("base"));
                        view.put("salesforce", g == null ? null : g.get("sf"));
                        view.put("erp", g == null ? null : g.get("erp"));
                        view.put("pending", g == null ? null : g.get("pending"));
                        groups.put(group, view);
                    });
                    out.put("groups", groups);
                    out.put("openConflicts", reader.sql("SELECT " + CONFLICT_COLUMNS
                                    + " FROM sync.conflict_case WHERE sync_record_id = :id AND status = 'OPEN' "
                                    + "ORDER BY created_at")
                            .param("id", id).list());
                    return out;
                });
    }

    @Override
    public Page conflicts(ConflictFilter f, PageRequest page) {
        SqlFilter w = new SqlFilter().when(f.status() == null ? "OPEN" : f.status(), "status", "status = :status")
                .when(f.entity(), "entity", "entity = :entity").when(f.caseType(), "ctype", "case_type = :ctype")
                .after(page.cursor(), "created_at", "timestamptz", "id", "uuid", false);
        List<Map<String, Object>> list = reader.sql("SELECT " + CONFLICT_COLUMNS + " FROM sync.conflict_case"
                        + w.where() + " ORDER BY created_at, id LIMIT :lim")
                .params(w.params()).param("lim", page.fetch()).list();
        return Page.of(list, page, "createdAt", "id");
    }

    @Override
    @SuppressWarnings("unchecked")
    public Optional<Map<String, Object>> conflict(UUID id) {
        return reader.sql("SELECT " + CONFLICT_COLUMNS + """
                        , base_values AS base, sf_values AS salesforce, erp_values AS erp, sf_source_ts,
                          erp_source_ts, resolved_values, resolution_reason
                          FROM sync.conflict_case WHERE id = :id""")
                .param("id", id).optional().map(c -> {
                    Map<String, Object> out = new LinkedHashMap<>(c);
                    addTs(out, "salesforce", out.remove("sfSourceTs"));
                    addTs(out, "erp", out.remove("erpSourceTs"));
                    return out;
                });
    }

    @SuppressWarnings("unchecked")
    private static void addTs(Map<String, Object> out, String side, Object ts) {
        if (out.get(side) instanceof Map<?, ?> m && ts != null) {
            Map<String, Object> copy = new LinkedHashMap<>((Map<String, Object>) m);
            copy.put("sourceTs", ts);
            out.put(side, copy);
        }
    }

    @Override
    public List<Map<String, Object>> fieldPolicies() {
        return reader.sql("""
                SELECT entity, field_group, fields, strategy, source_of_truth, direction, skew_tolerance_ms, enabled,
                       version, updated_by, updated_at
                  FROM sync.field_policy ORDER BY entity, field_group""").list();
    }

    @Override
    public long openConflicts() {
        return jdbc.sql("SELECT count(*) FROM sync.conflict_case WHERE status = 'OPEN'").query(Long.class).single();
    }

    @Override
    public List<TimelineEntry> timeline(Collection<UUID> recordIds, Collection<UUID> correlationIds, int limit) {
        if (recordIds.isEmpty() && correlationIds.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("""
                SELECT id, case_type, field_group, status, strategy_applied, resolution, created_at, resolved_at,
                       correlation_id
                  FROM sync.conflict_case
                 WHERE sync_record_id = ANY(:records) OR correlation_id = ANY(:corrs)
                 ORDER BY created_at, id LIMIT :lim""")
                .param("records", recordIds.toArray(UUID[]::new))
                .param("corrs", correlationIds.toArray(UUID[]::new)).param("lim", limit)
                .query((rs, n) -> {
                    Timestamp resolved = rs.getTimestamp("resolved_at");
                    String group = rs.getString("field_group");
                    return new TimelineEntry(rs.getTimestamp("created_at").toInstant(), "HUB", "CONFLICT",
                            "conflict:" + rs.getString("id"), rs.getString("case_type")
                            + (group == null ? "" : " on " + group) + " (" + rs.getString("strategy_applied") + ")"
                            + (resolved == null ? "" : ", resolved " + rs.getString("resolution")),
                            rs.getString("status"), rs.getString("correlation_id"));
                }).list();
    }
}
