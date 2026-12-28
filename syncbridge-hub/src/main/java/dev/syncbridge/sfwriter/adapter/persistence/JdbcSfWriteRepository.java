package dev.syncbridge.sfwriter.adapter.persistence;

import dev.syncbridge.sfwriter.api.SfWriteRequest;
import dev.syncbridge.sfwriter.port.WriteLane;
import dev.syncbridge.sfwriter.api.WriteOrigin;
import dev.syncbridge.sfwriter.port.SfWriteRepository;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** ENT-08 on PostgreSQL. Times are database time (leases and back-off). */
@org.springframework.stereotype.Repository
public class JdbcSfWriteRepository implements SfWriteRepository {

    private static final TypeReference<LinkedHashMap<String, @Nullable Object>> FIELDS = new TypeReference<>() {
    };
    private static final TypeReference<List<WriteOrigin>> ORIGINS = new TypeReference<>() {
    };
    private static final String LANE_RANK = "CASE %s WHEN 'LIVE' THEN 0 WHEN 'REPAIR' THEN 1 ELSE 2 END";
    private final JdbcClient jdbc;
    private final JsonMapper json;

    public JdbcSfWriteRepository(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    public boolean hasOpen(String sobject, String recordKey) {
        return jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM sfwriter.sf_write_request WHERE sobject = :sobject
                                  AND record_key = :key AND status IN ('PENDING', 'IN_FLIGHT'))""")
                .param("sobject", sobject).param("key", recordKey).query(Boolean.class).single();
    }

    @Override
    public boolean withdrawPending(String sobject, String recordKey, String ref) {
        return jdbc.sql("""
                DELETE FROM sfwriter.sf_write_request
                 WHERE sobject = :sobject AND record_key = :key AND status = 'PENDING'
                   AND jsonb_array_length(origins) = 1 AND origins -> 0 ->> 'ref' = :ref""")
                .param("sobject", sobject).param("key", recordKey).param("ref", ref)
                .update() == 1;
    }

    @Override
    public long upsertPending(SfWriteRequest r) {
        return jdbc.sql("""
                INSERT INTO sfwriter.sf_write_request (sobject, operation, external_id_field, record_key, fields, lane,
                       origins, correlation_id)
                VALUES (:sobject, :operation, :extField, :key, CAST(:fields AS jsonb), :lane, CAST(:origins AS jsonb),
                        :corr)
                ON CONFLICT (sobject, record_key) WHERE status = 'PENDING' DO UPDATE
                   SET fields = sf_write_request.fields || EXCLUDED.fields,
                       origins = sf_write_request.origins || EXCLUDED.origins,
                       lane = CASE WHEN %s < %s THEN EXCLUDED.lane ELSE sf_write_request.lane END,
                       correlation_id = EXCLUDED.correlation_id,
                       updated_at = now()
                RETURNING id""".formatted(LANE_RANK.formatted("EXCLUDED.lane"),
                        LANE_RANK.formatted("sf_write_request.lane")))
                .param("sobject", r.sobject()).param("key", r.recordKey())
                .param("operation", r.isUpsert() ? "UPSERT" : "UPDATE").param("extField", r.externalIdField())
                .param("fields", json.writeValueAsString(r.fields())).param("lane", r.lane().name())
                .param("origins", json.writeValueAsString(List.of(r.origin()))).param("corr", r.correlationId())
                .query(Long.class).single();
    }

    @Override
    public int recoverExpired() {
        jdbc.sql("""
                UPDATE sfwriter.sf_write_request p
                   SET fields = s.fields || p.fields, origins = s.origins || p.origins, updated_at = now()
                  FROM sfwriter.sf_write_request s
                 WHERE s.status = 'IN_FLIGHT' AND s.lease_until < now() AND p.status = 'PENDING'
                   AND p.sobject = s.sobject AND p.record_key = s.record_key""").update();
        int merged = jdbc.sql("""
                DELETE FROM sfwriter.sf_write_request s
                 WHERE s.status = 'IN_FLIGHT' AND s.lease_until < now()
                   AND EXISTS (SELECT 1 FROM sfwriter.sf_write_request p WHERE p.status = 'PENDING'
                                  AND p.sobject = s.sobject AND p.record_key = s.record_key)""").update();
        int requeued = jdbc.sql("""
                UPDATE sfwriter.sf_write_request
                   SET status = 'PENDING', claimed_by = NULL, lease_until = NULL, batch_id = NULL, updated_at = now()
                 WHERE status = 'IN_FLIGHT' AND lease_until < now()""").update();
        return merged + requeued;
    }

    @Override
    public List<ClaimedWrite> claim(UUID batchId, String worker, int max, Duration lease, Set<WriteLane> lanes) {
        if (lanes.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("""
                WITH pick AS (
                    SELECT sobject, lane, operation, external_id_field FROM sfwriter.sf_write_request
                     WHERE status = 'PENDING' AND next_attempt_at <= now() AND lane IN (:lanes)
                     ORDER BY %s, next_attempt_at, id LIMIT 1),
                due AS (
                    SELECT r.id FROM sfwriter.sf_write_request r JOIN pick ON r.sobject = pick.sobject
                                                                    AND r.lane = pick.lane
                                                                    AND r.operation = pick.operation
                                                                    AND r.external_id_field IS NOT DISTINCT FROM
                                                                        pick.external_id_field
                     WHERE r.status = 'PENDING' AND r.next_attempt_at <= now()
                       AND NOT EXISTS (SELECT 1 FROM sfwriter.sf_write_request f
                                        WHERE f.status = 'IN_FLIGHT' AND f.sobject = r.sobject
                                          AND f.record_key = r.record_key)
                     ORDER BY r.next_attempt_at, r.id
                     LIMIT :max
                     FOR UPDATE OF r SKIP LOCKED)
                UPDATE sfwriter.sf_write_request w
                   SET status = 'IN_FLIGHT', batch_id = :batch, claimed_by = :worker,
                       lease_until = now() + make_interval(secs => :lease), updated_at = now()
                  FROM due WHERE w.id = due.id
                RETURNING w.id, w.sobject, w.record_key, w.fields::text AS fields, w.lane, w.origins::text AS origins,
                          w.correlation_id, w.attempts, w.external_id_field""".formatted(LANE_RANK.formatted("lane")))
                .param("max", max).param("batch", batchId).param("worker", worker)
                .param("lanes", lanes.stream().map(Enum::name).toList())
                .param("lease", lease.toMillis() / 1000.0)
                .query(this::claimed).list().stream()
                .sorted(java.util.Comparator.comparingLong(ClaimedWrite::id)).toList();
    }

    @Override
    public boolean succeeded(long id, UUID batchId) {
        return jdbc.sql("""
                UPDATE sfwriter.sf_write_request
                   SET status = 'SUCCEEDED', completed_at = now(), updated_at = now(), lease_until = NULL,
                       sf_error_code = NULL, sf_error_message = NULL
                 WHERE id = :id AND status = 'IN_FLIGHT' AND batch_id = :batch""")
                .param("id", id).param("batch", batchId).update() == 1;
    }

    @Override
    public boolean retry(long id, UUID batchId, String errorCode, @Nullable String message, Duration delay) {
        // a newer pending request for the record may exist: merge into it instead of breaking ux_write_pending
        int merged = jdbc.sql("""
                UPDATE sfwriter.sf_write_request p
                   SET fields = s.fields || p.fields, origins = s.origins || p.origins, updated_at = now()
                  FROM sfwriter.sf_write_request s
                 WHERE s.id = :id AND s.status = 'IN_FLIGHT' AND s.batch_id = :batch AND p.status = 'PENDING'
                   AND p.sobject = s.sobject AND p.record_key = s.record_key""")
                .param("id", id).param("batch", batchId).update();
        if (merged == 1) {
            return jdbc.sql("DELETE FROM sfwriter.sf_write_request WHERE id = :id AND batch_id = :batch")
                    .param("id", id).param("batch", batchId).update() == 1;
        }
        return jdbc.sql("""
                UPDATE sfwriter.sf_write_request
                   SET status = 'PENDING', attempts = attempts + 1,
                       next_attempt_at = now() + make_interval(secs => :delay), claimed_by = NULL,
                       lease_until = NULL, batch_id = NULL, sf_error_code = :code, sf_error_message = :msg,
                       updated_at = now()
                 WHERE id = :id AND status = 'IN_FLIGHT' AND batch_id = :batch""")
                .param("delay", delay.toMillis() / 1000.0).param("code", errorCode).param("msg", message)
                .param("id", id).param("batch", batchId).update() == 1;
    }

    @Override
    public boolean defer(long id, UUID batchId, String errorCode, Duration delay) {
        int merged = jdbc.sql("""
                UPDATE sfwriter.sf_write_request p
                   SET fields = s.fields || p.fields, origins = s.origins || p.origins, updated_at = now()
                  FROM sfwriter.sf_write_request s
                 WHERE s.id = :id AND s.status = 'IN_FLIGHT' AND s.batch_id = :batch AND p.status = 'PENDING'
                   AND p.sobject = s.sobject AND p.record_key = s.record_key""")
                .param("id", id).param("batch", batchId).update();
        if (merged == 1) {
            return jdbc.sql("DELETE FROM sfwriter.sf_write_request WHERE id = :id AND batch_id = :batch")
                    .param("id", id).param("batch", batchId).update() == 1;
        }
        return jdbc.sql("""
                UPDATE sfwriter.sf_write_request
                   SET status = 'PENDING', next_attempt_at = now() + make_interval(secs => :delay), claimed_by = NULL,
                       lease_until = NULL, batch_id = NULL, sf_error_code = :code, updated_at = now()
                 WHERE id = :id AND status = 'IN_FLIGHT' AND batch_id = :batch""")
                .param("delay", delay.toMillis() / 1000.0).param("code", errorCode)
                .param("id", id).param("batch", batchId).update() == 1;
    }

    @Override
    public boolean failed(long id, UUID batchId, String errorCode, @Nullable String message) {
        return jdbc.sql("""
                UPDATE sfwriter.sf_write_request
                   SET status = 'FAILED', attempts = attempts + 1, completed_at = now(), lease_until = NULL,
                       sf_error_code = :code, sf_error_message = :msg, updated_at = now()
                 WHERE id = :id AND status = 'IN_FLIGHT' AND batch_id = :batch""")
                .param("code", errorCode).param("msg", message).param("id", id).param("batch", batchId)
                .update() == 1;
    }

    private ClaimedWrite claimed(ResultSet rs, int n) throws SQLException {
        // exact decimals: a price read back as a double would leave the hub as 13000.0 (money is never a double)
        Map<String, @Nullable Object> fields = json.readerFor(FIELDS)
                .with(tools.jackson.databind.DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
                .readValue(rs.getString("fields"));
        return new ClaimedWrite(rs.getLong("id"), rs.getString("sobject"), rs.getString("record_key"), fields,
                WriteLane.valueOf(rs.getString("lane")), json.readValue(rs.getString("origins"), ORIGINS),
                rs.getObject("correlation_id", UUID.class), rs.getInt("attempts"), rs.getString("external_id_field"));
    }
}
