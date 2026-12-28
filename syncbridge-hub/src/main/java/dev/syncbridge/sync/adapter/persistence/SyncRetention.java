package dev.syncbridge.sync.adapter.persistence;

import dev.syncbridge.platform.api.RetentionDataSource;
import dev.syncbridge.platform.api.RetentionTarget;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** WF-17 rule for conflict cases (docs/10 §8): closed cases after 400 days; open cases are never purged. */
@Repository
public class SyncRetention implements RetentionTarget {

    private static final Map<String, String> RULES = Map.of(
            "sync.conflict_case", "status <> 'OPEN' AND resolved_at < now() - interval '400 days'"
    );

    private final JdbcClient jdbc;

    public SyncRetention(RetentionDataSource retention) {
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
