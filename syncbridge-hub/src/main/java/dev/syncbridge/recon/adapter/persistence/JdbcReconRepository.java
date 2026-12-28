package dev.syncbridge.recon.adapter.persistence;

import dev.syncbridge.recon.domain.DiffType;
import dev.syncbridge.recon.domain.ReconDiff;
import dev.syncbridge.recon.domain.RepairAction;
import dev.syncbridge.recon.domain.ReconRun;
import dev.syncbridge.recon.port.ReconRepository;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** {@link ReconRepository} over {@code recon.reconciliation_run} and {@code recon.reconciliation_diff}. */
@org.springframework.stereotype.Repository
public class JdbcReconRepository implements ReconRepository {

    private static final String RUN_COLUMNS = """
            id, trigger, scope, since, status, records_compared, diffs_found, diffs_auto_repaired, skipped_in_flight,
            api_calls_used, requested_by, reason, error_code, correlation_id, started_at, completed_at""";
    private static final String DIFF_COLUMNS = """
            id, run_id, entity, sf_id, erp_id, diff_type, field_group, details::text AS details, repair_action,
            auto_repairable, status, repair_ref, actioned_at""";
    private static final TypeReference<Map<String, @Nullable Object>> MAP = new TypeReference<>() {
    };

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public JdbcReconRepository(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    public Instant databaseNow() {
        return jdbc.sql("SELECT now()").query((rs, n) -> rs.getTimestamp(1).toInstant()).single();
    }

    @Override
    public Optional<ReconDiff> openFor(String entity, String recordKey, DiffType type, @Nullable String fieldGroup) {
        return jdbc.sql("SELECT " + DIFF_COLUMNS + " FROM recon.reconciliation_diff " + """
                 WHERE status = 'OPEN' AND entity = :entity AND record_key = :key
                  AND diff_type = :type AND coalesce(field_group, '') = coalesce(CAST(:group AS text), '')""")
                .param("entity", entity).param("key", recordKey).param("type", type.name())
                .param("group", fieldGroup).query(this::diff).optional();
    }

    @Override
    public boolean insertRun(ReconRun r) {
        return jdbc.sql("""
                INSERT INTO recon.reconciliation_run (id, trigger, scope, since, status, requested_by, reason,
                                                      correlation_id)
                VALUES (:id, :trigger, :scope, :since, 'RUNNING', :by, :reason, :corr)
                ON CONFLICT DO NOTHING""")
                .param("id", r.id()).param("trigger", r.trigger().name())
                .param("scope", r.scope().toArray(String[]::new)).param("since", ts(r.since()))
                .param("by", r.requestedBy()).param("reason", r.reason()).param("corr", r.correlationId())
                .update() == 1;
    }

    @Override
    public Optional<ReconRun> findRun(UUID id) {
        return jdbc.sql("SELECT " + RUN_COLUMNS + " FROM recon.reconciliation_run WHERE id = :id").param("id", id)
                .query(JdbcReconRepository::run).optional();
    }

    @Override
    public List<ReconRun> recentRuns(int limit) {
        return jdbc.sql("SELECT " + RUN_COLUMNS + " FROM recon.reconciliation_run ORDER BY started_at DESC LIMIT :n")
                .param("n", limit).query(JdbcReconRepository::run).list();
    }

    @Override
    public Optional<Instant> lastCompletedStart(boolean fullOnly) {
        return jdbc.sql("SELECT max(started_at) FROM recon.reconciliation_run WHERE status = 'COMPLETED'"
                        + (fullOnly ? " AND since IS NULL" : ""))
                .query((rs, n) -> instant(rs, 1)).optional().filter(java.util.Objects::nonNull);
    }

    @Override
    public boolean finishRun(UUID id, ReconRun.Status status, ReconRun.Counters c, @Nullable String errorCode) {
        return jdbc.sql("""
                UPDATE recon.reconciliation_run
                   SET status = :status, records_compared = :compared, diffs_found = :diffs,
                       diffs_auto_repaired = :repaired, skipped_in_flight = :skipped, api_calls_used = :calls,
                       error_code = :code, completed_at = now(), updated_at = now()
                 WHERE id = :id AND status = 'RUNNING'""")
                .param("id", id).param("status", status.name()).param("compared", c.compared())
                .param("diffs", c.diffs()).param("repaired", c.autoRepaired()).param("skipped", c.skippedInFlight())
                .param("calls", c.apiCalls()).param("code", errorCode).update() == 1;
    }

    @Override
    public boolean insertDiff(ReconDiff d) {
        return jdbc.sql("""
                INSERT INTO recon.reconciliation_diff (id, run_id, entity, sf_id, erp_id, diff_type, field_group,
                                                       details, repair_action, auto_repairable)
                VALUES (:id, :run, :entity, :sf, :erp, :type, :group, CAST(:details AS jsonb), :action, :auto)
                ON CONFLICT DO NOTHING""")
                .param("id", d.id()).param("run", d.runId()).param("entity", d.entity()).param("sf", d.sfId())
                .param("erp", d.erpId()).param("type", d.type().name()).param("group", d.fieldGroup())
                .param("details", json.writeValueAsString(d.details())).param("action", d.repairAction().name())
                .param("auto", d.autoRepairable()).update() == 1;
    }

    @Override
    public Optional<ReconDiff> findDiff(UUID id) {
        return jdbc.sql("SELECT " + DIFF_COLUMNS + " FROM recon.reconciliation_diff WHERE id = :id").param("id", id)
                .query(this::diff).optional();
    }

    @Override
    public List<ReconDiff> diffsOf(UUID runId) {
        return jdbc.sql("SELECT " + DIFF_COLUMNS + " FROM recon.reconciliation_diff WHERE run_id = :run"
                        + " ORDER BY created_at, id")
                .param("run", runId).query(this::diff).list();
    }

    @Override
    public List<ReconDiff> inStatus(ReconDiff.Status status, int limit) {
        return jdbc.sql("SELECT " + DIFF_COLUMNS + " FROM recon.reconciliation_diff WHERE status = :status"
                        + " ORDER BY updated_at, id LIMIT :n")
                .param("status", status.name()).param("n", limit).query(this::diff).list();
    }

    @Override
    public int autoResolve(String entity, String recordKey, DiffType type, @Nullable String fieldGroup) {
        return jdbc.sql("""
                UPDATE recon.reconciliation_diff SET status = 'AUTO_RESOLVED', updated_at = now()
                 WHERE status = 'OPEN' AND entity = :entity AND record_key = :key AND diff_type = :type
                   AND coalesce(field_group, '') = coalesce(CAST(:group AS text), '')""")
                .param("entity", entity).param("key", recordKey).param("type", type.name())
                .param("group", fieldGroup).update();
    }

    @Override
    public boolean repairWriteFailed(UUID id, @Nullable String code, @Nullable String message) {
        return jdbc.sql("""
                UPDATE recon.reconciliation_diff
                   SET status = 'REPAIR_FAILED',
                       details = jsonb_set(details, '{repairFailure}',
                                           jsonb_build_object('code', CAST(:code AS text), 'message', CAST(:message AS text),
                                                              'at', now())),
                       updated_at = now()
                 WHERE id = :id AND status = 'REPAIR_QUEUED'""")
                .param("id", id).param("code", code).param("message", message)
                .update() == 1;
    }

    @Override
    public boolean changeStatus(UUID id, ReconDiff.Status from, ReconDiff.Status to, @Nullable String repairRef,
                                @Nullable String actionedBy, @Nullable String reason,
                                @Nullable Map<String, @Nullable Object> verification) {
        return jdbc.sql("""
                UPDATE recon.reconciliation_diff
                   SET status = :to, repair_ref = coalesce(:ref, repair_ref),
                       actioned_by = coalesce(:by, actioned_by), action_reason = coalesce(:reason, action_reason),
                       actioned_at = CASE WHEN CAST(:by AS text) IS NOT NULL OR CAST(:ref AS text) IS NOT NULL THEN now()
                                        ELSE actioned_at END,
                       details = CASE WHEN CAST(:verification AS jsonb) IS NULL THEN details
                                      ELSE jsonb_set(details, '{verification}', CAST(:verification AS jsonb)) END,
                       verified_at = CASE WHEN CAST(:verification AS jsonb) IS NULL THEN verified_at ELSE now() END,
                       updated_at = now()
                 WHERE id = :id AND status = :from""")
                .param("id", id).param("from", from.name()).param("to", to.name()).param("ref", repairRef)
                .param("by", actionedBy).param("reason", reason)
                .param("verification", verification == null ? null : json.writeValueAsString(verification))
                .update() == 1;
    }

    private static ReconRun run(ResultSet rs, int n) throws SQLException {
        String[] scope = (String[]) rs.getArray("scope").getArray();
        return new ReconRun(rs.getObject("id", UUID.class), ReconRun.Trigger.valueOf(rs.getString("trigger")),
                Arrays.asList(scope), instant(rs, "since"), ReconRun.Status.valueOf(rs.getString("status")),
                new ReconRun.Counters(rs.getInt("records_compared"), rs.getInt("diffs_found"),
                        rs.getInt("diffs_auto_repaired"), rs.getInt("skipped_in_flight"), rs.getInt("api_calls_used")),
                rs.getString("requested_by"), rs.getString("reason"), rs.getString("error_code"),
                rs.getObject("correlation_id", UUID.class), instant(rs, "started_at"), instant(rs, "completed_at"));
    }

    private ReconDiff diff(ResultSet rs, int n) throws SQLException {
        return new ReconDiff(rs.getObject("id", UUID.class), rs.getObject("run_id", UUID.class),
                rs.getString("entity"), rs.getString("sf_id"), rs.getString("erp_id"),
                DiffType.valueOf(rs.getString("diff_type")), rs.getString("field_group"),
                json.readValue(rs.getString("details"), MAP), RepairAction.valueOf(rs.getString("repair_action")),
                rs.getBoolean("auto_repairable"), ReconDiff.Status.valueOf(rs.getString("status")),
                rs.getString("repair_ref"), instant(rs, "actioned_at"));
    }

    private static @Nullable Timestamp ts(@Nullable Instant i) {
        return i == null ? null : Timestamp.from(i);
    }

    private static @Nullable Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp t = rs.getTimestamp(column);
        return t == null ? null : t.toInstant();
    }

    private static @Nullable Instant instant(ResultSet rs, int column) throws SQLException {
        Timestamp t = rs.getTimestamp(column);
        return t == null ? null : t.toInstant();
    }
}
