package dev.syncbridge.sync.adapter.persistence;

import dev.syncbridge.sync.domain.ConflictCase;
import dev.syncbridge.sync.port.ConflictCaseRepository;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

@Repository
class JdbcConflictCaseRepository implements ConflictCaseRepository {

    private static final TypeReference<Map<String, @Nullable String>> VALUES = new TypeReference<>() {
    };
    private static final String COLUMNS = "id, case_type, sync_record_id, entity, field_group,"
            + " base_values::text AS base_values, sf_values::text AS sf_values, erp_values::text AS erp_values,"
            + " sf_source_ts, erp_source_ts, strategy_applied, status, resolution,"
            + " resolved_values::text AS resolved_values, resolution_reason, resolved_by, resolved_at,"
            + " trigger_inbox_event_id, correlation_id, version";
    private final JdbcClient jdbc;
    private final JsonMapper json;

    JdbcConflictCaseRepository(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    @Override
    public Optional<ConflictCase> findOpenForUpdate(UUID syncRecordId, ConflictCase.Type type,
                                                    @Nullable String fieldGroup) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM sync.conflict_case"
                        + " WHERE sync_record_id = :record AND case_type = :type"
                        + " AND coalesce(field_group, '') = coalesce(:group, '') AND status = 'OPEN' FOR UPDATE")
                .param("record", syncRecordId).param("type", type.name()).param("group", fieldGroup)
                .query(this::map).optional();
    }

    @Override
    public Optional<ConflictCase> findForUpdate(UUID id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM sync.conflict_case WHERE id = :id FOR UPDATE")
                .param("id", id).query(this::map).optional();
    }

    @Override
    public Optional<ConflictCase> find(UUID id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM sync.conflict_case WHERE id = :id")
                .param("id", id).query(this::map).optional();
    }

    @Override
    public List<ConflictCase> list(ConflictCase.@Nullable Status status, int limit) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM sync.conflict_case"
                        + " WHERE (CAST(:status AS text) IS NULL OR status = :status)"
                        + " ORDER BY created_at, id LIMIT :limit")
                .param("status", status == null ? null : status.name()).param("limit", limit)
                .query(this::map).list();
    }

    @Override
    public boolean insert(ConflictCase c) {
        return jdbc.sql("INSERT INTO sync.conflict_case (id, case_type, sync_record_id, entity, field_group,"
                        + " base_values, sf_values, erp_values, sf_source_ts, erp_source_ts, strategy_applied, status,"
                        + " trigger_inbox_event_id, correlation_id)"
                        + " VALUES (:id, :type, :record, :entity, :group, CAST(:base AS jsonb), CAST(:sf AS jsonb),"
                        + " CAST(:erp AS jsonb), :sfTs, :erpTs, :strategy, 'OPEN', :trigger, :corr)"
                        + " ON CONFLICT DO NOTHING")
                .param("id", c.id()).param("type", c.type().name()).param("record", c.syncRecordId())
                .param("entity", c.entity()).param("group", c.fieldGroup()).param("base", write(c.baseValues()))
                .param("sf", write(c.sfValues())).param("erp", write(c.erpValues()))
                .param("sfTs", ts(c.sfSourceTs())).param("erpTs", ts(c.erpSourceTs()))
                .param("strategy", c.strategyApplied()).param("trigger", c.triggerInboxEventId())
                .param("corr", c.correlationId())
                .update() == 1;
    }

    @Override
    public boolean updateValues(ConflictCase c) {
        return jdbc.sql("UPDATE sync.conflict_case SET base_values = CAST(:base AS jsonb), sf_values = CAST(:sf AS jsonb),"
                        + " erp_values = CAST(:erp AS jsonb), sf_source_ts = :sfTs, erp_source_ts = :erpTs,"
                        + " trigger_inbox_event_id = :trigger, version = version + 1, updated_at = now()"
                        + " WHERE id = :id AND status = 'OPEN' AND version = :version")
                .param("base", write(c.baseValues())).param("sf", write(c.sfValues()))
                .param("erp", write(c.erpValues())).param("sfTs", ts(c.sfSourceTs()))
                .param("erpTs", ts(c.erpSourceTs())).param("trigger", c.triggerInboxEventId())
                .param("id", c.id()).param("version", c.version())
                .update() == 1;
    }

    @Override
    public boolean close(UUID id, long expectedVersion, ConflictCase.Status status,
                         ConflictCase.@Nullable Choice choice, @Nullable Map<String, @Nullable String> resolvedValues,
                         @Nullable String reason, @Nullable String resolvedBy, Instant at) {
        if (status == ConflictCase.Status.OPEN) {
            throw new IllegalArgumentException("close needs a closed status");
        }
        return jdbc.sql("UPDATE sync.conflict_case SET status = :status, resolution = :choice,"
                        + " resolved_values = CAST(:values AS jsonb), resolution_reason = :reason,"
                        + " resolved_by = :by, resolved_at = :at, version = version + 1, updated_at = now()"
                        + " WHERE id = :id AND status = 'OPEN' AND version = :version")
                .param("status", status.name()).param("choice", choice == null ? null : choice.name())
                .param("values", write(resolvedValues)).param("reason", reason).param("by", resolvedBy)
                .param("at", Timestamp.from(at)).param("id", id).param("version", expectedVersion)
                .update() == 1;
    }

    @Override
    public long countOpen() {
        return jdbc.sql("SELECT count(*) FROM sync.conflict_case WHERE status = 'OPEN'").query(Long.class).single();
    }

    private @Nullable String write(@Nullable Map<String, @Nullable String> values) {
        return values == null ? null : json.writeValueAsString(values);
    }

    private @Nullable Map<String, @Nullable String> read(@Nullable String text) {
        return text == null ? null : json.readValue(text, VALUES);
    }

    private static @Nullable Timestamp ts(@Nullable Instant i) {
        return i == null ? null : Timestamp.from(i);
    }

    private static @Nullable Instant instant(ResultSet rs, String column) throws SQLException {
        Timestamp t = rs.getTimestamp(column);
        return t == null ? null : t.toInstant();
    }

    private ConflictCase map(ResultSet rs, int n) throws SQLException {
        String choice = rs.getString("resolution");
        return new ConflictCase(rs.getObject("id", UUID.class), ConflictCase.Type.valueOf(rs.getString("case_type")),
                rs.getObject("sync_record_id", UUID.class), rs.getString("entity"), rs.getString("field_group"),
                read(rs.getString("base_values")), read(rs.getString("sf_values")), read(rs.getString("erp_values")),
                instant(rs, "sf_source_ts"), instant(rs, "erp_source_ts"), rs.getString("strategy_applied"),
                ConflictCase.Status.valueOf(rs.getString("status")),
                choice == null ? null : ConflictCase.Choice.valueOf(choice), read(rs.getString("resolved_values")),
                rs.getString("resolution_reason"), rs.getString("resolved_by"), instant(rs, "resolved_at"),
                rs.getObject("trigger_inbox_event_id", Long.class), rs.getObject("correlation_id", UUID.class),
                rs.getLong("version"));
    }
}
