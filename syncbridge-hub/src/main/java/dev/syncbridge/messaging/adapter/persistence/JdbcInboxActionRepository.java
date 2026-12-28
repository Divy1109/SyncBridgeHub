package dev.syncbridge.messaging.adapter.persistence;

import dev.syncbridge.messaging.port.InboxActionRepository;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class JdbcInboxActionRepository implements InboxActionRepository {

    private static final String COLUMNS = "id, source, entity, entity_id, event_type, status, last_error_code, "
            + "correlation_id";

    private final JdbcClient jdbc;

    JdbcInboxActionRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<Row> lock(long id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM messaging.inbox_event WHERE id = :id FOR UPDATE")
                .param("id", id).query(JdbcInboxActionRepository::row).optional();
    }

    @Override
    public Optional<Row> find(long id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM messaging.inbox_event WHERE id = :id")
                .param("id", id).query(JdbcInboxActionRepository::row).optional();
    }

    @Override
    public long openBefore(Row row) {
        return jdbc.sql("""
                SELECT count(*) FROM messaging.inbox_event
                 WHERE entity = :entity AND entity_id = :eid AND id < :id
                   AND status IN ('RECEIVED','NEEDS_FETCH','QUARANTINED')""")
                .param("entity", row.entity()).param("eid", row.entityId()).param("id", row.id())
                .query(Long.class).single();
    }

    @Override
    public void retry(long id) {
        jdbc.sql("""
                UPDATE messaging.inbox_event
                   SET status = 'RECEIVED', attempts = 0, next_attempt_at = now(), claimed_by = NULL,
                       lease_until = NULL, updated_at = now()
                 WHERE id = :id AND status = 'QUARANTINED'""").param("id", id).update();
    }

    @Override
    public void skip(long id, String note) {
        jdbc.sql("""
                UPDATE messaging.inbox_event
                   SET status = 'SKIPPED', outcome_note = left(:note, 500), processed_at = now(), claimed_by = NULL,
                       lease_until = NULL, updated_at = now()
                 WHERE id = :id AND status = 'QUARANTINED'""").param("id", id).param("note", note).update();
    }

    private static Row row(ResultSet rs, int n) throws SQLException {
        return new Row(rs.getLong("id"), rs.getString("source"), rs.getString("entity"), rs.getString("entity_id"),
                rs.getString("event_type"), rs.getString("status"), rs.getString("last_error_code"),
                rs.getObject("correlation_id", UUID.class));
    }
}
