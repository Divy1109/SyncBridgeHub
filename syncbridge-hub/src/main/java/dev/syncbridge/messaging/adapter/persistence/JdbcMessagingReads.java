package dev.syncbridge.messaging.adapter.persistence;

import dev.syncbridge.messaging.api.MessagingReads;
import dev.syncbridge.platform.api.Page;
import dev.syncbridge.platform.api.PageRequest;
import dev.syncbridge.platform.api.SqlReader;
import dev.syncbridge.platform.api.SqlFilter;
import dev.syncbridge.platform.api.TimelineEntry;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class JdbcMessagingReads implements MessagingReads {

    private static final String INBOX_COLUMNS = """
            id, source, event_id, entity, entity_id, event_type, status, attempts, last_error_code, outcome_note,
            received_at, processed_at, correlation_id""";

    private final JdbcClient jdbc;
    private final SqlReader reader;

    JdbcMessagingReads(JdbcClient jdbc, SqlReader reader) {
        this.jdbc = jdbc;
        this.reader = reader;
    }

    @Override
    public Page inboxEvents(InboxFilter f, PageRequest page, boolean withPayload) {
        SqlFilter w = new SqlFilter().when(f.status(), "status", "status = :status")
                .when(f.source(), "source", "source = :source").when(f.entity(), "entity", "entity = :entity")
                .when(f.entityId(), "eid", "entity_id = :eid").when(f.correlationId(), "corr", "correlation_id = :corr")
                .when(ts(f.from()), "from", "received_at >= :from").when(ts(f.to()), "to", "received_at < :to")
                .after(page.cursor(), "id", "bigint", "id", "bigint", true);
        List<Map<String, Object>> list = reader.sql("SELECT " + INBOX_COLUMNS + (withPayload ? ", payload" : "")
                        + " FROM messaging.inbox_event" + w.where() + " ORDER BY id DESC LIMIT :lim")
                .params(w.params()).param("lim", page.fetch()).list();
        return Page.of(list, page, "id", "id");
    }

    @Override
    public Map<String, Object> backlog() {
        Map<String, Object> out = new LinkedHashMap<>(reader.sql("""
                SELECT count(*) FILTER (WHERE status IN ('RECEIVED','NEEDS_FETCH')) AS inbox_pending,
                       coalesce(extract(epoch FROM now() - min(received_at)
                                FILTER (WHERE status IN ('RECEIVED','NEEDS_FETCH')))::bigint, 0) AS inbox_oldest_age_seconds,
                       count(*) FILTER (WHERE status = 'QUARANTINED') AS inbox_quarantined
                  FROM messaging.inbox_event WHERE status IN ('RECEIVED','NEEDS_FETCH','QUARANTINED')""")
                .single());
        out.putAll(reader.sql("""
                SELECT count(*) AS outbox_unpublished,
                       coalesce(extract(epoch FROM now() - min(created_at))::bigint, 0) AS outbox_oldest_age_seconds
                  FROM messaging.outbox_event WHERE published_at IS NULL""").single());
        return out;
    }

    @Override
    public long openDlqMessages() {
        return jdbc.sql("SELECT count(*) FROM messaging.dlq_message WHERE status = 'NEW'").query(Long.class).single();
    }

    @Override
    public Map<String, Long> eventsPerChannelSince(Instant since) {
        Map<String, Long> out = new HashMap<>();
        jdbc.sql("""
                SELECT channel, count(*) AS n FROM messaging.inbox_event
                 WHERE channel IS NOT NULL AND received_at >= :since GROUP BY channel""")
                .param("since", Timestamp.from(since))
                .query((rs, n) -> out.put(rs.getString("channel"), rs.getLong("n"))).list();
        return out;
    }

    @Override
    public Page dlqMessages(DlqFilter f, PageRequest page) {
        String queue = f.queue() == null ? null : switch (f.queue()) {
            case "commands" -> "syncbridge-erp-commands-dlq.fifo";
            case "events" -> "syncbridge-erp-events-dlq.fifo";
            default -> throw new IllegalArgumentException("queue must be commands or events");
        };
        SqlFilter w = new SqlFilter().when(queue, "queue", "queue_name = :queue")
                .when(f.status(), "status", "status = :status").when(f.messageType(), "mtype", "message_type = :mtype")
                .when(ts(f.from()), "from", "ingested_at >= :from").when(ts(f.to()), "to", "ingested_at < :to")
                .after(page.cursor(), "ingested_at", "timestamptz", "id", "uuid", true);
        List<Map<String, Object>> list = reader.sql("""
                SELECT id, CASE WHEN queue_name LIKE '%commands%' THEN 'commands' ELSE 'events' END AS queue,
                       message_type, message_group_id, status,
                       coalesce((attributes ->> 'ApproximateReceiveCount')::int, 0) AS receive_count,
                       last_failure_code, ingested_at, correlation_id, version
                  FROM messaging.dlq_message""" + w.where() + " ORDER BY ingested_at DESC, id DESC LIMIT :lim")
                .params(w.params()).param("lim", page.fetch()).list();
        return Page.of(list, page, "ingestedAt", "id");
    }

    @Override
    public Optional<Map<String, Object>> dlqMessage(UUID id) {
        return reader.sql("""
                SELECT id, CASE WHEN queue_name LIKE '%commands%' THEN 'commands' ELSE 'events' END AS queue,
                       message_type, message_group_id, status,
                       coalesce((attributes ->> 'ApproximateReceiveCount')::int, 0) AS receive_count,
                       last_failure_code, ingested_at, correlation_id, command_id, body, attributes,
                       replay_outbox_message_id AS replay_message_id, actioned_by, action_reason, actioned_at, version
                  FROM messaging.dlq_message WHERE id = :id""").param("id", id).optional()
                .map(m -> {
                    Map<String, Object> out = new LinkedHashMap<>(m);
                    Object command = m.get("commandId");
                    out.put("failures", command == null ? List.of() : reader.sql("""
                            SELECT source_kind, source_ref, attempt, error_class, error_code, error_message, occurred_at
                              FROM messaging.message_failure
                             WHERE source_ref = :ref OR source_ref LIKE :prefix
                             ORDER BY occurred_at, id LIMIT 50""")
                            .param("ref", command.toString()).param("prefix", command + ":%").list());
                    return out;
                });
    }

    @Override
    public Optional<Map<String, Object>> inboxEvent(long id) {
        return reader.sql("SELECT " + INBOX_COLUMNS + " FROM messaging.inbox_event WHERE id = :id").param("id", id)
                .optional();
    }

    @Override
    public Optional<Long> inboxEventId(String source, String eventId) {
        return jdbc.sql("SELECT id FROM messaging.inbox_event WHERE source = :s AND event_id = :e")
                .param("s", source).param("e", eventId).query(Long.class).optional();
    }

    @Override
    public Optional<Long> firstQuarantined(EntityKey key) {
        return jdbc.sql("""
                SELECT min(id) FROM messaging.inbox_event
                 WHERE entity = :entity AND entity_id = :eid AND status = 'QUARANTINED'""")
                .param("entity", key.entity()).param("eid", key.entityId()).query(Long.class).optional()
                .filter(java.util.Objects::nonNull);
    }

    @Override
    public Optional<QueuedEvent> waitingResync(EntityKey key) {
        // claimed_by IS NULL: a claimed row's read may already have started, so it cannot serve a later request
        return jdbc.sql("""
                SELECT id, correlation_id FROM messaging.inbox_event
                 WHERE entity = :entity AND entity_id = :eid AND status = 'NEEDS_FETCH' AND source = 'HUB_COMMAND'
                   AND event_type = 'RESYNC' AND claimed_by IS NULL
                 ORDER BY id LIMIT 1""")
                .param("entity", key.entity()).param("eid", key.entityId())
                .query((rs, i) -> new QueuedEvent(rs.getLong("id"), rs.getObject("correlation_id", UUID.class)))
                .optional();
    }

    @Override
    public List<Map<String, Object>> recentInboxEvents(Collection<EntityKey> keys, int limit) {
        if (keys.isEmpty()) {
            return List.of();
        }
        return reader.sql("SELECT " + INBOX_COLUMNS + " FROM messaging.inbox_event WHERE (entity, entity_id) IN ("
                        + pairs(keys) + ") ORDER BY id DESC LIMIT :lim")
                .params(pairParams(keys)).param("lim", limit).list();
    }

    @Override
    public Map<EntityKey, Long> quarantinedPerKey(Collection<EntityKey> keys) {
        Map<EntityKey, Long> out = new HashMap<>();
        if (keys.isEmpty()) {
            return out;
        }
        jdbc.sql("SELECT entity, entity_id, count(*) AS n FROM messaging.inbox_event WHERE status = 'QUARANTINED' "
                        + "AND (entity, entity_id) IN (" + pairs(keys) + ") GROUP BY entity, entity_id")
                .params(pairParams(keys))
                .query((rs, n) -> out.put(new EntityKey(rs.getString("entity"), rs.getString("entity_id")),
                        rs.getLong("n"))).list();
        return out;
    }

    @Override
    public List<EntityKey> keysWithCorrelation(UUID correlationId) {
        return jdbc.sql("""
                SELECT DISTINCT entity, entity_id FROM messaging.inbox_event WHERE correlation_id = :c LIMIT 100""")
                .param("c", correlationId)
                .query((rs, n) -> new EntityKey(rs.getString("entity"), rs.getString("entity_id"))).list();
    }

    @Override
    public List<TimelineEntry> timelineForKeys(Collection<EntityKey> keys, int limit) {
        if (keys.isEmpty()) {
            return List.of();
        }
        List<TimelineEntry> out = new ArrayList<>(jdbc.sql("SELECT " + INBOX_COLUMNS
                        + " FROM messaging.inbox_event WHERE (entity, entity_id) IN (" + pairs(keys)
                        + ") ORDER BY id LIMIT :lim")
                .params(pairParams(keys)).param("lim", limit).query(JdbcMessagingReads::inboxEntries).list()
                .stream().flatMap(List::stream).toList());
        out.addAll(jdbc.sql("SELECT id, source, entity, entity_id, received_at, correlation_id "
                        + "FROM messaging.inbox_duplicate WHERE (entity, entity_id) IN (" + pairs(keys)
                        + ") ORDER BY id LIMIT :lim")
                .params(pairParams(keys)).param("lim", limit)
                .query((rs, n) -> new TimelineEntry(instant(rs, "received_at"), "HUB", "DUPLICATE_BLOCKED",
                        "dup:" + rs.getLong("id"), "Same event delivered again; ignored", "BLOCKED",
                        rs.getString("correlation_id"))).list());
        return out;
    }

    @Override
    public List<TimelineEntry> timelineForCorrelations(Collection<UUID> ids, int limit) {
        if (ids.isEmpty()) {
            return List.of();
        }
        UUID[] corr = ids.toArray(UUID[]::new);
        List<TimelineEntry> out = new ArrayList<>(jdbc.sql("SELECT " + INBOX_COLUMNS
                        + " FROM messaging.inbox_event WHERE correlation_id = ANY(:c) ORDER BY id LIMIT :lim")
                .param("c", corr).param("lim", limit).query(JdbcMessagingReads::inboxEntries).list()
                .stream().flatMap(List::stream).toList());
        out.addAll(jdbc.sql("""
                SELECT id, message_type, destination, created_at, published_at, attempts, correlation_id
                  FROM messaging.outbox_event WHERE correlation_id = ANY(:c) ORDER BY id LIMIT :lim""")
                .param("c", corr).param("lim", limit)
                .query((rs, n) -> {
                    Timestamp published = rs.getTimestamp("published_at");
                    return new TimelineEntry(published == null ? instant(rs, "created_at") : published.toInstant(),
                            "HUB", "COMMAND_PUBLISHED", "outbox:" + rs.getLong("id"),
                            rs.getString("message_type") + " → " + ("ERP_COMMANDS".equals(rs.getString("destination"))
                                    ? "syncbridge-erp-commands.fifo" : "syncbridge-erp-events.fifo"),
                            published == null ? "PENDING" : "PUBLISHED", rs.getString("correlation_id"));
                }).list());
        out.addAll(jdbc.sql("""
                SELECT id, source_kind, source_ref, attempt, error_class, error_code, occurred_at, correlation_id
                  FROM messaging.message_failure WHERE correlation_id = ANY(:c) ORDER BY id LIMIT :lim""")
                .param("c", corr).param("lim", limit)
                .query((rs, n) -> new TimelineEntry(instant(rs, "occurred_at"),
                        rs.getString("source_kind").startsWith("ERP") ? "ERP" : "HUB", "FAILURE",
                        "failure:" + rs.getLong("id"), rs.getString("source_kind") + " attempt " + rs.getInt("attempt")
                        + " failed: " + rs.getString("error_code"), rs.getString("error_class"),
                        rs.getString("correlation_id"))).list());
        out.addAll(jdbc.sql("""
                SELECT id, message_type, last_failure_code, status, ingested_at, correlation_id
                  FROM messaging.dlq_message WHERE correlation_id = ANY(:c) ORDER BY ingested_at LIMIT :lim""")
                .param("c", corr).param("lim", limit)
                .query((rs, n) -> new TimelineEntry(instant(rs, "ingested_at"), "HUB", "DLQ_MESSAGE",
                        "dlq:" + rs.getString("id"), rs.getString("message_type") + " dead-lettered"
                        + (rs.getString("last_failure_code") == null ? "" : " (" + rs.getString("last_failure_code") + ")"),
                        rs.getString("status"), rs.getString("correlation_id"))).list());
        return out;
    }

    private static List<TimelineEntry> inboxEntries(ResultSet rs, int n) throws SQLException {
        String source = rs.getString("source");
        String system = source.startsWith("SF_") ? "SALESFORCE" : "ERP_EVENT".equals(source) ? "ERP" : "HUB";
        String ref = "inbox:" + rs.getLong("id");
        String what = rs.getString("event_type") + " " + rs.getString("entity") + " " + rs.getString("entity_id")
                + " (" + source + ")";
        String corr = rs.getString("correlation_id");
        List<TimelineEntry> out = new ArrayList<>(2);
        out.add(new TimelineEntry(instant(rs, "received_at"), system, "INBOX_RECEIVED", ref, what, "RECEIVED", corr));
        Timestamp processed = rs.getTimestamp("processed_at");
        if (processed != null) {
            String note = rs.getString("outcome_note");
            out.add(new TimelineEntry(processed.toInstant(), "HUB", "INBOX_PROCESSED", ref,
                    what + (note == null ? "" : ": " + note), rs.getString("status"), corr));
        } else if ("QUARANTINED".equals(rs.getString("status"))) {
            out.add(new TimelineEntry(instant(rs, "received_at"), "HUB", "INBOX_QUARANTINED", ref,
                    what + " quarantined: " + rs.getString("last_error_code"), "QUARANTINED", corr));
        }
        return out;
    }

    private static String pairs(Collection<EntityKey> keys) {
        StringBuilder b = new StringBuilder();
        for (int i = 0; i < keys.size(); i++) {
            b.append(i == 0 ? "" : ", ").append("(:e").append(i).append(", :i").append(i).append(')');
        }
        return b.toString();
    }

    private static Map<String, Object> pairParams(Collection<EntityKey> keys) {
        Map<String, Object> p = new HashMap<>();
        int i = 0;
        for (EntityKey k : keys) {
            p.put("e" + i, k.entity());
            p.put("i" + i, k.entityId());
            i++;
        }
        return p;
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        return rs.getTimestamp(column).toInstant();
    }

    private static Timestamp ts(Instant i) {
        return i == null ? null : Timestamp.from(i);
    }
}
