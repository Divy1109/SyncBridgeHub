package dev.syncbridge.messaging.adapter.persistence;

import dev.syncbridge.messaging.api.InboxClaim;
import dev.syncbridge.messaging.api.InboxSource;
import dev.syncbridge.messaging.api.InboxStatus;
import dev.syncbridge.messaging.port.InboxClaimRepository;
import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * TX-02 head-of-key claim (CR-02): a row is claimable when it is due, its lease is free and no earlier row of the same
 * key is still pending or quarantined. {@code FOR UPDATE SKIP LOCKED} lets workers claim disjoint heads; the row
 * predicates are re-checked on the locked row version, so a row claimed and committed meanwhile is not taken twice.
 */
@Repository
class JdbcInboxClaimRepository implements InboxClaimRepository {

    private final JdbcClient jdbc;

    JdbcInboxClaimRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public List<InboxClaim> claimHeads(Set<InboxStatus> claimable, int max, Duration lease, String workerId) {
        return jdbc.sql("""
                UPDATE messaging.inbox_event e
                   SET claimed_by = :worker,
                       lease_until = now() + make_interval(secs => :leaseSeconds),
                       updated_at = now()
                 WHERE e.id IN (
                       SELECT i.id FROM messaging.inbox_event i
                        WHERE i.status IN (:claimable)
                          AND i.next_attempt_at <= now()
                          AND (i.lease_until IS NULL OR i.lease_until < now())
                          AND NOT EXISTS (SELECT 1 FROM messaging.inbox_event p
                                           WHERE p.entity = i.entity AND p.entity_id = i.entity_id AND p.id < i.id
                                             AND p.status IN ('RECEIVED', 'NEEDS_FETCH', 'QUARANTINED'))
                        ORDER BY i.next_attempt_at, i.id
                        LIMIT :max
                        FOR UPDATE SKIP LOCKED)
                RETURNING e.id, e.source, e.event_id, e.entity, e.entity_id, e.event_type, e.source_timestamp,
                          e.source_version, e.commit_user, e.change_origin, e.changed_fields, e.payload::text AS payload,
                          e.correlation_id, e.status, e.attempts, e.claimed_by""")
                .param("worker", workerId)
                .param("leaseSeconds", lease.toMillis() / 1000.0)
                .param("claimable", claimable.stream().map(Enum::name).toList())
                .param("max", max)
                .query(JdbcInboxClaimRepository::claim)
                .list()
                .stream().sorted((a, b) -> Long.compare(a.id(), b.id())).toList();
    }

    @Override
    public boolean lockIfStillClaimed(long id, String workerId) {
        return jdbc.sql("""
                SELECT id FROM messaging.inbox_event
                 WHERE id = :id AND claimed_by = :worker AND lease_until > now()
                   AND status IN ('RECEIVED', 'NEEDS_FETCH')
                   FOR UPDATE""")
                .param("id", id).param("worker", workerId)
                .query(Long.class).optional().isPresent();
    }

    @Override
    public boolean finish(long id, String workerId, InboxStatus terminal, @Nullable String note) {
        return jdbc.sql("""
                UPDATE messaging.inbox_event
                   SET status = :status, outcome_note = :note, processed_at = now(), claimed_by = NULL,
                       lease_until = NULL, updated_at = now()
                 WHERE id = :id AND claimed_by = :worker AND status IN ('RECEIVED', 'NEEDS_FETCH')""")
                .param("status", terminal.name()).param("note", note).param("id", id).param("worker", workerId)
                .update() == 1;
    }

    @Override
    public Optional<Failed> recordFailure(long id, String workerId, String errorCode, @Nullable String note,
                                          boolean quarantine, int maxAttempts, Duration retryIn) {
        return jdbc.sql("""
                UPDATE messaging.inbox_event
                   SET attempts = attempts + 1,
                       status = CASE WHEN :quarantine OR attempts + 1 >= :maxAttempts THEN 'QUARANTINED'
                                     ELSE status END,
                       next_attempt_at = now() + make_interval(secs => :retrySeconds),
                       last_error_code = :code, outcome_note = :note,
                       claimed_by = NULL, lease_until = NULL, updated_at = now()
                 WHERE id = :id AND claimed_by = :worker AND status IN ('RECEIVED', 'NEEDS_FETCH')
                RETURNING status, attempts""")
                .param("quarantine", quarantine).param("maxAttempts", maxAttempts)
                .param("retrySeconds", retryIn.toMillis() / 1000.0).param("code", errorCode).param("note", note)
                .param("id", id).param("worker", workerId)
                .query((rs, n) -> new Failed(InboxStatus.valueOf(rs.getString(1)), rs.getInt(2)))
                .optional();
    }

    @Override
    public boolean retryQuarantined(long id) {
        return jdbc.sql("""
                UPDATE messaging.inbox_event
                   SET status = 'RECEIVED', attempts = 0, next_attempt_at = now(), updated_at = now()
                 WHERE id = :id AND status = 'QUARANTINED'""")
                .param("id", id).update() == 1;
    }

    @Override
    public boolean skipQuarantined(long id, String reason) {
        return jdbc.sql("""
                UPDATE messaging.inbox_event
                   SET status = 'SKIPPED', outcome_note = :reason, processed_at = now(), updated_at = now()
                 WHERE id = :id AND status = 'QUARANTINED'""")
                .param("id", id).param("reason", reason).update() == 1;
    }

    private static InboxClaim claim(ResultSet rs, int n) throws SQLException {
        Timestamp ts = rs.getTimestamp("source_timestamp");
        Array fields = rs.getArray("changed_fields");
        return new InboxClaim(rs.getLong("id"), InboxSource.valueOf(rs.getString("source")), rs.getString("event_id"),
                rs.getString("entity"), rs.getString("entity_id"), rs.getString("event_type"),
                ts == null ? null : ts.toInstant(), rs.getString("source_version"), rs.getString("commit_user"),
                rs.getString("change_origin"), fields == null ? List.of() : List.of((String[]) fields.getArray()),
                rs.getString("payload"), rs.getObject("correlation_id", UUID.class),
                InboxStatus.valueOf(rs.getString("status")), rs.getInt("attempts"), rs.getString("claimed_by"));
    }
}
