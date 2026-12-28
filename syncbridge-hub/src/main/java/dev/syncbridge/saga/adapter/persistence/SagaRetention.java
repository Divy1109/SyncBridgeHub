package dev.syncbridge.saga.adapter.persistence;

import dev.syncbridge.platform.api.RetentionDataSource;
import dev.syncbridge.platform.api.RetentionTarget;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** WF-17 rule for sagas (docs/10 §8): finished sagas after 400 days, with their steps (cascade); a saga in progress or waiting for attention is never purged. */
@Repository
public class SagaRetention implements RetentionTarget {

    private static final Map<String, String> RULES = Map.of(
            "saga.saga_instance", "status IN ('COMPLETED', 'COMPENSATED') AND coalesce(completed_at, updated_at) < now() - interval '400 days'"
    );

    private final JdbcClient jdbc;

    public SagaRetention(RetentionDataSource retention) {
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
