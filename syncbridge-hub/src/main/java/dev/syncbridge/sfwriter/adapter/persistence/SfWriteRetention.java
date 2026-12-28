package dev.syncbridge.sfwriter.adapter.persistence;

import dev.syncbridge.platform.api.RetentionDataSource;
import dev.syncbridge.platform.api.RetentionTarget;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** WF-17 rule for Salesforce write requests (docs/10 §8): pending and in-flight writes are never purged. */
@Repository
public class SfWriteRetention implements RetentionTarget {

    private static final Map<String, String> RULES = Map.of(
            "sfwriter.sf_write_request", "(status = 'SUCCEEDED' AND coalesce(completed_at, updated_at) < now() - interval '7 days') OR (status = 'FAILED' AND coalesce(completed_at, updated_at) < now() - interval '30 days')"
    );

    private final JdbcClient jdbc;

    public SfWriteRetention(RetentionDataSource retention) {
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
