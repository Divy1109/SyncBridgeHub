package dev.syncbridge.recon.adapter.persistence;

import dev.syncbridge.platform.api.RetentionDataSource;
import dev.syncbridge.platform.api.RetentionTarget;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** WF-17 rule for reconciliation history (docs/10 §8): finished runs after 90 days with their diffs (cascade), except runs with a diff still open, being repaired or failed. */
@Repository
public class ReconRetention implements RetentionTarget {

    private static final Map<String, String> RULES = Map.of(
            "recon.reconciliation_run", "status <> 'RUNNING' AND completed_at < now() - interval '90 days' AND NOT EXISTS (SELECT 1 FROM recon.reconciliation_diff d WHERE d.run_id = reconciliation_run.id AND d.status IN ('OPEN', 'REPAIR_QUEUED', 'REPAIR_APPLIED', 'REPAIR_FAILED'))"
    );

    private final JdbcClient jdbc;

    public ReconRetention(RetentionDataSource retention) {
        this.jdbc = JdbcClient.create(retention.dataSource());
    }

    @Override
    public List<String> tables() {
        return RULES.keySet().stream().sorted().toList();
    }

    @Override
    public int purgeBatch(String table, int limit) {
        String condition = RULES.get(table);
        if (condition == null) {
            throw new IllegalArgumentException("not purged here: " + table);
        }
        return jdbc.sql(RetentionTarget.batchDelete(table, condition)).param("limit", limit).update();
    }
}
