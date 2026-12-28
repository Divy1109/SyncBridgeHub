package dev.syncbridge.sync.adapter.persistence;

import dev.syncbridge.sync.domain.GroupState;
import dev.syncbridge.sync.domain.SyncRecord;
import dev.syncbridge.sync.domain.SyncStatus;
import dev.syncbridge.sync.port.SyncRecordRepository;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** ENT-05 with {@code group_state} as jsonb. */
@Repository
class JdbcSyncRecordRepository implements SyncRecordRepository {

    private static final TypeReference<Map<String, GroupState>> GROUPS = new TypeReference<>() {
    };
    private final JdbcClient jdbc;
    private final JsonMapper json;

    JdbcSyncRecordRepository(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    public Optional<Seen> seenBySfId(String entity, String sfId) {
        return seen("sf_id", entity, sfId);
    }

    @Override
    public Optional<Seen> seenByErpId(String entity, String erpId) {
        return seen("erp_id", entity, erpId);
    }

    private Optional<Seen> seen(String column, String entity, String key) {
        return jdbc.sql("""
                SELECT r.id, r.entity, r.sf_id, r.erp_id, r.status, r.group_state::text AS group_state, r.sf_version,
                       r.erp_version, r.version, r.last_synced_at, r.last_correlation_id, r.updated_at,
                       EXISTS (SELECT 1 FROM sync.conflict_case c WHERE c.sync_record_id = r.id AND c.status = 'OPEN')
                           AS open_case
                  FROM sync.sync_record r WHERE r.entity = :entity AND r.""" + column + " = :key")
                .param("entity", entity).param("key", key)
                .query((rs, n) -> new Seen(map(rs, n), rs.getTimestamp("updated_at").toInstant(),
                        rs.getBoolean("open_case")))
                .optional();
    }

    @Override
    public Optional<SyncRecord> findBySfIdForUpdate(String entity, String sfId) {
        return jdbc.sql("""
                SELECT id, entity, sf_id, erp_id, status, group_state::text AS group_state, sf_version, erp_version,
                       version, last_synced_at, last_correlation_id
                  FROM sync.sync_record WHERE entity = :entity AND sf_id = :sfId FOR UPDATE""")
                .param("entity", entity).param("sfId", sfId)
                .query(this::map).optional();
    }

    @Override
    public Optional<SyncRecord> findByErpIdForUpdate(String entity, String erpId) {
        return jdbc.sql("""
                SELECT id, entity, sf_id, erp_id, status, group_state::text AS group_state, sf_version, erp_version,
                       version, last_synced_at, last_correlation_id
                  FROM sync.sync_record WHERE entity = :entity AND erp_id = :erpId FOR UPDATE""")
                .param("entity", entity).param("erpId", erpId)
                .query(this::map).optional();
    }

    @Override
    public Optional<SyncRecord> findByIdForUpdate(java.util.UUID id) {
        return jdbc.sql("""
                SELECT id, entity, sf_id, erp_id, status, group_state::text AS group_state, sf_version, erp_version,
                       version, last_synced_at, last_correlation_id
                  FROM sync.sync_record WHERE id = :id FOR UPDATE""")
                .param("id", id)
                .query(this::map).optional();
    }

    @Override
    public Optional<SyncRecord> findById(java.util.UUID id) {
        return jdbc.sql("""
                SELECT id, entity, sf_id, erp_id, status, group_state::text AS group_state, sf_version, erp_version,
                       version, last_synced_at, last_correlation_id
                  FROM sync.sync_record WHERE id = :id""")
                .param("id", id)
                .query(this::map).optional();
    }

    @Override
    public boolean insert(SyncRecord r) {
        return jdbc.sql("""
                INSERT INTO sync.sync_record (id, entity, sf_id, erp_id, status, group_state, sf_version, erp_version,
                       version, last_synced_at, last_correlation_id)
                VALUES (:id, :entity, :sfId, :erpId, :status, CAST(:groups AS jsonb), :sfVersion, :erpVersion, 0,
                        :lastSynced, :corr)
                ON CONFLICT DO NOTHING""")
                .param("id", r.id()).param("entity", r.entity()).param("sfId", r.sfId()).param("erpId", r.erpId())
                .param("status", r.status().name()).param("groups", json.writeValueAsString(r.groups()))
                .param("sfVersion", r.sfVersion()).param("erpVersion", r.erpVersion())
                .param("lastSynced", r.lastSyncedAt() == null ? null : Timestamp.from(r.lastSyncedAt()))
                .param("corr", r.lastCorrelationId())
                .update() == 1;
    }

    @Override
    public boolean update(SyncRecord r) {
        return jdbc.sql("""
                UPDATE sync.sync_record
                   SET erp_id = :erpId, status = :status, group_state = CAST(:groups AS jsonb), sf_version = :sfVersion,
                       erp_version = :erpVersion, last_synced_at = :lastSynced, last_correlation_id = :corr,
                       version = version + 1, updated_at = now()
                 WHERE id = :id AND version = :version""")
                .param("erpId", r.erpId()).param("status", r.status().name())
                .param("groups", json.writeValueAsString(r.groups())).param("sfVersion", r.sfVersion())
                .param("erpVersion", r.erpVersion())
                .param("lastSynced", r.lastSyncedAt() == null ? null : Timestamp.from(r.lastSyncedAt()))
                .param("corr", r.lastCorrelationId()).param("id", r.id()).param("version", r.version())
                .update() == 1;
    }

    private SyncRecord map(ResultSet rs, int n) throws SQLException {
        Timestamp synced = rs.getTimestamp("last_synced_at");
        Long erpVersion = rs.getObject("erp_version", Long.class);
        return new SyncRecord(rs.getObject("id", UUID.class), rs.getString("entity"), rs.getString("sf_id"),
                rs.getString("erp_id"), SyncStatus.valueOf(rs.getString("status")),
                json.readValue(rs.getString("group_state"), GROUPS), rs.getString("sf_version"),
                erpVersion, rs.getLong("version"),
                synced == null ? null : synced.toInstant(), rs.getObject("last_correlation_id", UUID.class));
    }
}
