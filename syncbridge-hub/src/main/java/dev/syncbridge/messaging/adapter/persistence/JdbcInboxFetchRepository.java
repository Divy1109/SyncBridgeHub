package dev.syncbridge.messaging.adapter.persistence;

import dev.syncbridge.messaging.api.InboxFetchQueue.FetchTask;
import dev.syncbridge.messaging.port.InboxFetchRepository;
import java.time.Duration;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** {@link InboxFetchRepository} on ENT-01; leases in database time. */
@Repository
class JdbcInboxFetchRepository implements InboxFetchRepository {

    private final JdbcClient jdbc;

    JdbcInboxFetchRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public List<FetchTask> claim(String worker, int limit, Duration lease) {
        return jdbc.sql("""
                        UPDATE messaging.inbox_event e
                           SET claimed_by = :worker, lease_until = now() + make_interval(secs => :lease),
                               attempts = e.attempts + 1, updated_at = now()
                         WHERE e.id IN (SELECT id FROM messaging.inbox_event
                                         WHERE status = 'NEEDS_FETCH' AND next_attempt_at <= now()
                                           AND (lease_until IS NULL OR lease_until < now())
                                         ORDER BY id LIMIT :limit FOR UPDATE SKIP LOCKED)
                           AND e.status = 'NEEDS_FETCH'
                        RETURNING e.id, e.entity, e.entity_id, e.event_type, e.source_timestamp, e.correlation_id,
                                  e.attempts""")
                .param("worker", worker).param("lease", (double) lease.toMillis() / 1000).param("limit", limit)
                .query((rs, i) -> {
                    OffsetDateTime ts = rs.getObject("source_timestamp", OffsetDateTime.class);
                    return new FetchTask(rs.getLong("id"), rs.getString("entity"), rs.getString("entity_id"),
                            rs.getString("event_type"), ts == null ? null : ts.toInstant(),
                            rs.getObject("correlation_id", UUID.class), rs.getInt("attempts"));
                }).list();
    }

    @Override
    public boolean close(long id, String worker, String note) {
        return jdbc.sql("""
                        UPDATE messaging.inbox_event
                           SET status = 'SKIPPED', outcome_note = left(:note, 500), processed_at = now(),
                               claimed_by = NULL, lease_until = NULL, updated_at = now()
                         WHERE id = :id AND claimed_by = :worker AND status = 'NEEDS_FETCH'""")
                .param("id", id).param("worker", worker).param("note", note).update() == 1;
    }

    @Override
    public void release(long id, String worker, Duration delay, String errorCode) {
        jdbc.sql("""
                        UPDATE messaging.inbox_event
                           SET claimed_by = NULL, lease_until = NULL, last_error_code = :code,
                               next_attempt_at = now() + make_interval(secs => :delay), updated_at = now()
                         WHERE id = :id AND claimed_by = :worker AND status = 'NEEDS_FETCH'""")
                .param("id", id).param("worker", worker).param("code", errorCode)
                .param("delay", (double) delay.toMillis() / 1000).update();
    }
}
