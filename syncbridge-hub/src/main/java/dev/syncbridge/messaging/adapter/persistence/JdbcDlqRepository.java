package dev.syncbridge.messaging.adapter.persistence;

import dev.syncbridge.messaging.port.DlqRepository;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class JdbcDlqRepository implements DlqRepository {

    private final JdbcClient jdbc;

    JdbcDlqRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public boolean insert(NewDlqMessage m) {
        return jdbc.sql("""
                INSERT INTO messaging.dlq_message (id, queue_name, sqs_message_id, message_group_id, deduplication_id,
                    message_type, command_id, body, attributes, last_failure_code, correlation_id)
                VALUES (:id, :queue, :sqs, :group, :dedup, :type, :command, CAST(:body AS jsonb),
                    CAST(:attributes AS jsonb), :code, :correlation)
                ON CONFLICT ON CONSTRAINT ux_dlq_message DO NOTHING""")
                .param("id", m.id()).param("queue", m.queueName()).param("sqs", m.sqsMessageId())
                .param("group", m.groupId()).param("dedup", m.deduplicationId()).param("type", m.messageType())
                .param("command", m.commandId()).param("body", m.bodyJson()).param("attributes", m.attributesJson())
                .param("code", m.lastFailureCode()).param("correlation", m.correlationId())
                .update() == 1;
    }

    @Override
    public Optional<DlqRow> lock(UUID id) {
        return jdbc.sql("""
                SELECT id, queue_name, message_group_id, message_type, command_id, body::text AS body, status, version,
                       correlation_id
                  FROM messaging.dlq_message WHERE id = :id FOR UPDATE""")
                .param("id", id)
                .query((rs, n) -> new DlqRow(rs.getObject("id", UUID.class), rs.getString("queue_name"),
                        rs.getString("message_group_id"), rs.getString("message_type"),
                        rs.getObject("command_id", UUID.class), rs.getString("body"), rs.getString("status"),
                        rs.getLong("version"), rs.getObject("correlation_id", UUID.class)))
                .optional();
    }

    @Override
    public Optional<DlqRow> find(UUID id) {
        return jdbc.sql("""
                SELECT id, queue_name, message_group_id, message_type, command_id, body::text AS body, status, version,
                       correlation_id
                  FROM messaging.dlq_message WHERE id = :id""")
                .param("id", id)
                .query((rs, n) -> new DlqRow(rs.getObject("id", UUID.class), rs.getString("queue_name"),
                        rs.getString("message_group_id"), rs.getString("message_type"),
                        rs.getObject("command_id", UUID.class), rs.getString("body"), rs.getString("status"),
                        rs.getLong("version"), rs.getObject("correlation_id", UUID.class)))
                .optional();
    }

    @Override
    public void action(UUID id, String status, @Nullable UUID replayMessageId, @Nullable String actor,
                       @Nullable String reason) {
        jdbc.sql("""
                UPDATE messaging.dlq_message
                   SET status = :status, replay_outbox_message_id = :replay, actioned_by = :actor,
                       action_reason = :reason, actioned_at = now(), version = version + 1, updated_at = now()
                 WHERE id = :id""")
                .param("status", status).param("replay", replayMessageId).param("actor", actor)
                .param("reason", reason).param("id", id).update();
    }

    @Override
    public void finish(UUID id, String status, @Nullable String outcomeCode) {
        jdbc.sql("""
                UPDATE messaging.dlq_message
                   SET status = :status, last_failure_code = coalesce(:code, last_failure_code),
                       version = version + 1, updated_at = now()
                 WHERE id = :id""")
                .param("status", status).param("code", outcomeCode).param("id", id).update();
    }

    @Override
    public Optional<String> lastFailureCode(String sourceRef) {
        return jdbc.sql("""
                SELECT error_code FROM messaging.message_failure WHERE source_ref = :ref
                 ORDER BY occurred_at DESC, id DESC LIMIT 1""")
                .param("ref", sourceRef).query(String.class).optional();
    }

    @Override
    public long countOpen() {
        return jdbc.sql("SELECT count(*) FROM messaging.dlq_message WHERE status IN ('NEW', 'REPLAY_REQUESTED')")
                .query(Long.class).single();
    }
}
