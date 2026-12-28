package dev.syncbridge.ingest.adapter.persistence;

import dev.syncbridge.ingest.api.IngestReads;
import dev.syncbridge.platform.api.SqlReader;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Repository;

@Repository
class JdbcIngestReads implements IngestReads {

    private final SqlReader reader;

    JdbcIngestReads(SqlReader reader) {
        this.reader = reader;
    }

    @Override
    public List<Map<String, Object>> channels() {
        return reader.sql("""
                SELECT channel, subscription_state, encode(replay_id, 'base64') AS replay_id_base64,
                       last_event_commit_ts, last_received_at,
                       CASE WHEN last_event_commit_ts IS NULL THEN NULL
                            ELSE greatest(0, extract(epoch FROM now() - last_event_commit_ts))::bigint
                       END AS lag_seconds, leader_epoch
                  FROM ingest.listener_checkpoint ORDER BY channel""").list();
    }

    @Override
    public Optional<Map<String, Object>> backfill(UUID id) {
        return reader.sql("""
                SELECT id, entity, trigger, status, method, window_start, window_end, records_found, records_enqueued,
                       api_calls_used, requested_by, reason, error_code, started_at, completed_at, created_at,
                       correlation_id
                  FROM ingest.backfill_run WHERE id = :id""").param("id", id).optional();
    }
}
