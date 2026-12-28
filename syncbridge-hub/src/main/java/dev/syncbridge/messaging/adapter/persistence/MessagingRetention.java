package dev.syncbridge.messaging.adapter.persistence;

import dev.syncbridge.platform.api.RetentionDataSource;
import dev.syncbridge.platform.api.RetentionTarget;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** WF-17 rules for the messaging tables (docs/10 §8): never `RECEIVED`, `NEEDS_FETCH` or `QUARANTINED` inbox rows, unpublished outbox rows, or DLQ messages still waiting for an operator. */
@Repository
public class MessagingRetention implements RetentionTarget {

    private static final Map<String, String> RULES = Map.of(
            "messaging.inbox_event", "status IN ('PROCESSED', 'STALE', 'ECHO', 'DUPLICATE_BUSINESS_KEY', 'SKIPPED') AND coalesce(processed_at, updated_at) < now() - interval '30 days'",
            "messaging.inbox_duplicate", "received_at < now() - interval '30 days'",
            "messaging.outbox_event", "published_at < now() - interval '7 days'",
            "messaging.message_failure", "occurred_at < now() - interval '30 days'",
            "messaging.dlq_message", "status IN ('REPLAYED', 'REPLAYED_STALE', 'DISCARDED') AND coalesce(actioned_at, updated_at) < now() - interval '90 days'"
    );

    private final JdbcClient jdbc;

    public MessagingRetention(RetentionDataSource retention) {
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
