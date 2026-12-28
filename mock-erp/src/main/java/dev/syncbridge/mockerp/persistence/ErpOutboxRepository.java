package dev.syncbridge.mockerp.persistence;

import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** ERP-09: the ERP's own outbox, written in the same transaction as the change it reports. */
@Repository
public class ErpOutboxRepository {

    public record Pending(long id, UUID eventId, String type, String groupId, String body, int attempts, int copyNo) {

        /** SQS deduplication ID: the event ID for the original, with the copy number for a redelivery. */
        public String deduplicationId() {
            return copyNo == 0 ? eventId.toString() : eventId + "-" + copyNo;
        }
    }

    private final JdbcClient jdbc;

    public ErpOutboxRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public record Event(UUID eventId, String aggregate, String type, long version, java.time.Instant createdAt,
                        java.time.@org.jspecify.annotations.Nullable Instant publishedAt, int attempts) {
    }

    public List<Event> recent(int limit) {
        return jdbc.sql("""
                SELECT event_id, payload #>> '{aggregate,id}' AS aggregate, event_type AS type,
                       (payload #>> '{payload,version}')::bigint AS version, created_at, published_at, attempts
                  FROM erp.erp_outbox WHERE copy_no = 0 ORDER BY id DESC LIMIT :limit""")
                .param("limit", limit).query(Event.class).list();
    }

    public void insert(UUID eventId, String type, String groupId, String envelopeJson) {
        jdbc.sql("""
                INSERT INTO erp.erp_outbox (event_id, event_type, group_id, payload)
                VALUES (:id, :type, :group, CAST(:payload AS jsonb))""")
                .param("id", eventId).param("type", type).param("group", groupId).param("payload", envelopeJson)
                .update();
    }

    /** Unpublished heads of their groups, oldest first (single publisher instance, ERP-09). */
    public List<Pending> heads(int max) {
        return jdbc.sql("""
                SELECT o.id, o.event_id, o.event_type, o.group_id, o.payload::text, o.attempts, o.copy_no
                  FROM erp.erp_outbox o
                 WHERE o.published_at IS NULL
                   AND NOT EXISTS (SELECT 1 FROM erp.erp_outbox p
                                    WHERE p.group_id = o.group_id AND p.published_at IS NULL AND p.id < o.id)
                 ORDER BY o.id LIMIT :max""")
                .param("max", max)
                .query((rs, n) -> new Pending(rs.getLong(1), rs.getObject(2, UUID.class), rs.getString(3),
                        rs.getString(4), rs.getString(5), rs.getInt(6), rs.getInt(7))).list();
    }

    public enum Redelivery { QUEUED, NOT_FOUND, NOTHING_TO_OVERTAKE }

    /**
     * ERPADM-06: queues {@code copies} more deliveries of an event at the tail of its group. With
     * {@code outOfOrder} a newer event of the same group must exist, so the copies arrive after it (UC-16).
     */
    public Redelivery redeliver(UUID eventId, int copies, boolean outOfOrder) {
        var original = jdbc.sql("""
                SELECT id, event_type, group_id, payload::text FROM erp.erp_outbox
                 WHERE event_id = :e AND copy_no = 0 FOR UPDATE""")
                .param("e", eventId).query().listOfRows();
        if (original.isEmpty()) {
            return Redelivery.NOT_FOUND;
        }
        var o = original.getFirst();
        if (outOfOrder && jdbc.sql("""
                SELECT count(*) FROM erp.erp_outbox
                 WHERE group_id = :g AND id > :id AND copy_no = 0""")
                .param("g", o.get("group_id")).param("id", o.get("id")).query(Long.class).single() == 0) {
            return Redelivery.NOTHING_TO_OVERTAKE;
        }
        int next = jdbc.sql("SELECT coalesce(max(copy_no), 0) + 1 FROM erp.erp_outbox WHERE event_id = :e")
                .param("e", eventId).query(Integer.class).single();
        for (int i = 0; i < copies; i++) {
            jdbc.sql("""
                    INSERT INTO erp.erp_outbox (event_id, event_type, group_id, payload, copy_no)
                    VALUES (:id, :type, :group, CAST(:payload AS jsonb), :copy)""")
                    .param("id", eventId).param("type", o.get("event_type")).param("group", o.get("group_id"))
                    .param("payload", o.get("payload")).param("copy", next + i).update();
        }
        return Redelivery.QUEUED;
    }

    public void published(long id) {
        jdbc.sql("UPDATE erp.erp_outbox SET published_at = now() WHERE id = :id").param("id", id).update();
    }

    public void failed(long id) {
        jdbc.sql("UPDATE erp.erp_outbox SET attempts = attempts + 1 WHERE id = :id").param("id", id).update();
    }
}
