package dev.syncbridge.ingest.adapter.persistence;

import dev.syncbridge.platform.api.RetentionDataSource;
import dev.syncbridge.platform.api.RetentionTarget;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** WF-17 rule for backfill runs (docs/10 §8): finished runs after 90 days; pending and running runs are never purged. */
@Repository
public class IngestRetention implements RetentionTarget {

    private static final Map<String, String> RULES = Map.of(
            "ingest.backfill_run", "status NOT IN ('PENDING', 'RUNNING') AND coalesce(completed_at, updated_at) < now() - interval '90 days'"
    );

    private final JdbcClient jdbc;

    public IngestRetention(RetentionDataSource retention) {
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
