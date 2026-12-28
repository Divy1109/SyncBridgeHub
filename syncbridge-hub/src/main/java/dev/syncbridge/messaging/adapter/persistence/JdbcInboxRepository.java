package dev.syncbridge.messaging.adapter.persistence;

import dev.syncbridge.messaging.api.NewInboxEvent;
import dev.syncbridge.messaging.port.InboxRepository;
import java.sql.Timestamp;
import java.sql.Types;
import org.springframework.jdbc.core.SqlParameterValue;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** ENT-01 / ENT-20 with {@code JdbcClient} (docs/18 §5: named parameters). */
@Repository
class JdbcInboxRepository implements InboxRepository {

    private final JdbcClient jdbc;

    JdbcInboxRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public boolean insertIfAbsent(NewInboxEvent e, byte[] payloadHash) {
        return jdbc.sql("""
                INSERT INTO messaging.inbox_event (source, event_id, channel, replay_id, entity, entity_id, event_type,
                       source_timestamp, source_version, commit_user, change_origin, changed_fields, schema_id, payload,
                       payload_hash, correlation_id, status, last_error_code, outcome_note)
                VALUES (:source, :eventId, :channel, :replayId, :entity, :entityId, :eventType, :sourceTs,
                        :sourceVersion, :commitUser, :changeOrigin, :changedFields, :schemaId, CAST(:payload AS jsonb),
                        :payloadHash, :correlationId, :status, :lastErrorCode, :outcomeNote)
                ON CONFLICT ON CONSTRAINT ux_inbox_source_event DO NOTHING""")
                .param("source", e.source().name())
                .param("eventId", e.eventId())
                .param("channel", e.channel())
                .param("replayId", e.replayId())
                .param("entity", e.entity())
                .param("entityId", e.entityId())
                .param("eventType", e.eventType())
                .param("sourceTs", e.sourceTimestamp() == null ? null : Timestamp.from(e.sourceTimestamp()))
                .param("sourceVersion", e.sourceVersion())
                .param("commitUser", e.commitUser())
                .param("changeOrigin", e.changeOrigin())
                .param("changedFields", new SqlParameterValue(Types.ARRAY,
                        e.changedFields() == null ? null : e.changedFields().toArray(String[]::new)))
                .param("schemaId", e.schemaId())
                .param("payload", e.payloadJson())
                .param("payloadHash", payloadHash)
                .param("correlationId", e.correlationId())
                .param("status", e.initialStatus().name())
                .param("lastErrorCode", e.lastErrorCode())
                .param("outcomeNote", e.outcomeNote())
                .update() == 1;
    }

    @Override
    public boolean hasOpen(String entity, String entityId) {
        return jdbc.sql("""
                SELECT EXISTS (SELECT 1 FROM messaging.inbox_event WHERE entity = :entity AND entity_id = :id
                                  AND status IN ('RECEIVED', 'NEEDS_FETCH'))""")
                .param("entity", entity).param("id", entityId).query(Boolean.class).single();
    }

    @Override
    public void recordDuplicate(NewInboxEvent e) {
        jdbc.sql("""
                INSERT INTO messaging.inbox_duplicate (source, event_id, entity, entity_id, replay_id, correlation_id)
                VALUES (:source, :eventId, :entity, :entityId, :replayId, :correlationId)""")
                .param("source", e.source().name())
                .param("eventId", e.eventId())
                .param("entity", e.entity())
                .param("entityId", e.entityId())
                .param("replayId", e.replayId())
                .param("correlationId", e.correlationId())
                .update();
    }
}
