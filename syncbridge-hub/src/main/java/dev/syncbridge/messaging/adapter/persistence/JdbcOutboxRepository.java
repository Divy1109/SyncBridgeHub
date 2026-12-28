package dev.syncbridge.messaging.adapter.persistence;

import dev.syncbridge.messaging.api.Destination;
import dev.syncbridge.messaging.port.OutboxRepository;
import java.time.Duration;
import java.util.Comparator;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * ENT-12. The TX-04 claim takes only the head of each group (no earlier unpublished row in the group), due and with a
 * free lease, with {@code FOR UPDATE SKIP LOCKED}, so two relays never hold rows of one group at the same time.
 */
@Repository
class JdbcOutboxRepository implements OutboxRepository {

    private final JdbcClient jdbc;

    JdbcOutboxRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public long insert(UUID messageId, UUID commandId, Destination destination, String type, String groupId,
                       String aggregateType, String aggregateId, String envelopeJson, UUID correlationId,
                       @Nullable String causationRef) {
        return jdbc.sql("""
                INSERT INTO messaging.outbox_event (message_id, command_id, destination, message_type, message_group_id,
                       aggregate_type, aggregate_id, payload, correlation_id, causation_ref)
                VALUES (:messageId, :commandId, :destination, :type, :groupId, :aggregateType, :aggregateId,
                        CAST(:payload AS jsonb), :correlationId, :causationRef)
                RETURNING id""")
                .param("messageId", messageId).param("commandId", commandId).param("destination", destination.name())
                .param("type", type).param("groupId", groupId).param("aggregateType", aggregateType)
                .param("aggregateId", aggregateId).param("payload", envelopeJson).param("correlationId", correlationId)
                .param("causationRef", causationRef)
                .query(Long.class).single();
    }

    @Override
    public List<ClaimedOutbox> claimHeads(int max, Duration lease, String workerId) {
        return jdbc.sql("""
                UPDATE messaging.outbox_event e
                   SET claimed_by = :worker, lease_until = now() + make_interval(secs => :leaseSeconds)
                 WHERE e.id IN (
                       SELECT o.id FROM messaging.outbox_event o
                        WHERE o.published_at IS NULL
                          AND o.next_attempt_at <= now()
                          AND (o.lease_until IS NULL OR o.lease_until < now())
                          AND NOT EXISTS (SELECT 1 FROM messaging.outbox_event p
                                           WHERE p.message_group_id = o.message_group_id
                                             AND p.published_at IS NULL AND p.id < o.id)
                        ORDER BY o.id
                        LIMIT :max
                        FOR UPDATE SKIP LOCKED)
                RETURNING e.id, e.message_id, e.command_id, e.destination, e.message_type, e.message_group_id,
                          e.payload::text AS body, e.correlation_id, e.attempts, e.claimed_by""")
                .param("worker", workerId).param("leaseSeconds", lease.toMillis() / 1000.0).param("max", max)
                .query((rs, n) -> new ClaimedOutbox(rs.getLong("id"), rs.getObject("message_id", UUID.class),
                        rs.getObject("command_id", UUID.class), Destination.valueOf(rs.getString("destination")),
                        rs.getString("message_type"), rs.getString("message_group_id"), rs.getString("body"),
                        rs.getObject("correlation_id", UUID.class), rs.getInt("attempts"), rs.getString("claimed_by")))
                .list().stream().sorted(Comparator.comparingLong(ClaimedOutbox::id)).toList();
    }

    @Override
    public boolean markPublished(long id, String workerId, String sqsMessageId) {
        return jdbc.sql("""
                UPDATE messaging.outbox_event
                   SET published_at = now(), sqs_message_id = :sqsId, claimed_by = NULL, lease_until = NULL
                 WHERE id = :id AND claimed_by = :worker AND published_at IS NULL""")
                .param("sqsId", sqsMessageId).param("id", id).param("worker", workerId).update() == 1;
    }

    @Override
    public boolean markFailed(long id, String workerId, String error, Duration retryIn) {
        return jdbc.sql("""
                UPDATE messaging.outbox_event
                   SET attempts = attempts + 1, last_error = :error,
                       next_attempt_at = now() + make_interval(secs => :retrySeconds),
                       claimed_by = NULL, lease_until = NULL
                 WHERE id = :id AND claimed_by = :worker AND published_at IS NULL""")
                .param("error", error).param("retrySeconds", retryIn.toMillis() / 1000.0).param("id", id)
                .param("worker", workerId).update() == 1;
    }
}
