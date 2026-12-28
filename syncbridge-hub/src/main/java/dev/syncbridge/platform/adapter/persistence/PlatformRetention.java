package dev.syncbridge.platform.adapter.persistence;

import dev.syncbridge.platform.api.RetentionDataSource;
import dev.syncbridge.platform.api.RetentionTarget;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** WF-17 rule for the audit trail (docs/10 §8): events older than 400 days. */
@Repository
public class PlatformRetention implements RetentionTarget {

    private static final Map<String, String> RULES = Map.of(
            "platform.audit_event", "occurred_at < now() - interval '400 days'"
    );

    private final JdbcClient jdbc;

    public PlatformRetention(RetentionDataSource retention) {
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
