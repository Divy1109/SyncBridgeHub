package dev.syncbridge.sfwriter.adapter.persistence;

import dev.syncbridge.platform.api.SqlReader;
import dev.syncbridge.platform.api.TimelineEntry;
import dev.syncbridge.sfwriter.api.SfWriteReads;
import java.sql.Timestamp;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class JdbcSfWriteReads implements SfWriteReads {

    private final JdbcClient jdbc;
    private final SqlReader reader;

    JdbcSfWriteReads(JdbcClient jdbc, SqlReader reader) {
        this.jdbc = jdbc;
        this.reader = reader;
    }

    @Override
    public Map<String, Object> backlog() {
        return reader.sql("""
                SELECT count(*) AS sf_writes_pending,
                       coalesce(extract(epoch FROM now() - min(created_at))::bigint, 0) AS sf_writes_oldest_age_seconds
                  FROM sfwriter.sf_write_request WHERE status IN ('PENDING','IN_FLIGHT')""").single();
    }

    @Override
    public List<Map<String, Object>> pendingWrites(String recordKey) {
        return reader.sql("""
                SELECT id, sobject, record_key, fields, lane, status, attempts, next_attempt_at, sf_error_code,
                       created_at
                  FROM sfwriter.sf_write_request
                 WHERE record_key = :key AND status IN ('PENDING','IN_FLIGHT') ORDER BY id""")
                .param("key", recordKey).list();
    }

    @Override
    public List<TimelineEntry> timeline(Collection<String> keys, Collection<UUID> correlationIds, int limit) {
        if (keys.isEmpty() && correlationIds.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("""
                SELECT id, sobject, record_key, status, attempts, sf_error_code, created_at, completed_at,
                       correlation_id, (SELECT string_agg(k, ', ' ORDER BY k) FROM jsonb_object_keys(fields) k) AS names
                  FROM sfwriter.sf_write_request
                 WHERE record_key = ANY(:keys) OR correlation_id = ANY(:corrs)
                 ORDER BY id LIMIT :lim""")
                .param("keys", keys.toArray(String[]::new)).param("corrs", correlationIds.toArray(UUID[]::new))
                .param("lim", limit)
                .query((rs, n) -> {
                    Timestamp done = rs.getTimestamp("completed_at");
                    String error = rs.getString("sf_error_code");
                    return new TimelineEntry((done == null ? rs.getTimestamp("created_at") : done).toInstant(),
                            "SALESFORCE", "SF_WRITE", "write:" + rs.getLong("id"),
                            rs.getString("sobject") + " " + rs.getString("record_key") + ": " + rs.getString("names")
                                    + (error == null ? "" : " (" + error + ")"),
                            rs.getString("status"), rs.getString("correlation_id"));
                }).list();
    }
}
