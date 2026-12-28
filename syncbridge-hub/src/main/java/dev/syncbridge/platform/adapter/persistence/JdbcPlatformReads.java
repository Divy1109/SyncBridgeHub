package dev.syncbridge.platform.adapter.persistence;

import dev.syncbridge.platform.api.Page;
import dev.syncbridge.platform.api.PageRequest;
import dev.syncbridge.platform.api.PlatformReads;
import dev.syncbridge.platform.api.SqlReader;
import dev.syncbridge.platform.api.SqlFilter;
import dev.syncbridge.platform.api.TimelineEntry;
import java.sql.Timestamp;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class JdbcPlatformReads implements PlatformReads {

    private final JdbcClient jdbc;
    private final SqlReader reader;

    JdbcPlatformReads(JdbcClient jdbc, SqlReader reader) {
        this.jdbc = jdbc;
        this.reader = reader;
    }

    @Override
    public Page auditEvents(AuditFilter f, PageRequest page) {
        SqlFilter w = new SqlFilter().when(f.targetType(), "ttype", "target_type = :ttype")
                .when(f.targetId(), "tid", "target_id = :tid").when(f.actorId(), "actor", "actor_id = :actor")
                .when(f.action(), "action", "action = :action").when(f.outcome(), "outcome", "outcome = :outcome")
                .when(f.from() == null ? null : Timestamp.from(f.from()), "from", "occurred_at >= :from")
                .when(f.to() == null ? null : Timestamp.from(f.to()), "to", "occurred_at < :to")
                .after(page.cursor(), "occurred_at", "timestamptz", "id", "bigint", true);
        List<Map<String, Object>> list = reader.sql("""
                SELECT id, occurred_at, actor_type, actor_id, actor_name, actor_role, issuer, action, target_type, target_id,
                       reason, before, after, outcome, request_id, correlation_id
                  FROM platform.audit_event""" + w.where() + " ORDER BY occurred_at DESC, id DESC LIMIT :lim")
                .params(w.params()).param("lim", page.fetch()).list();
        return Page.of(list, page, "occurredAt", "id");
    }

    @Override
    public @Nullable String leaseHolder(String leaseName) {
        return jdbc.sql("SELECT holder FROM platform.leader_lease WHERE lease_name = :n AND expires_at > now()")
                .param("n", leaseName).query(String.class).optional().orElse(null);
    }

    @Override
    public List<Map<String, Object>> erpCircuits() {
        return reader.sql("""
                SELECT DISTINCT ON (target_id) target_id AS instance, after ->> 'state' AS state, occurred_at AS since
                  FROM platform.audit_event
                 WHERE action = 'ERP_CIRCUIT_STATE_CHANGED' AND occurred_at > now() - interval '7 days'
                 ORDER BY target_id, occurred_at DESC, id DESC""").list();
    }

    @Override
    public List<TimelineEntry> auditTimeline(Collection<String> targetIds, Collection<String> correlationIds,
                                             int limit) {
        if (targetIds.isEmpty() && correlationIds.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("""
                SELECT id, occurred_at, action, target_type, target_id, outcome, actor_type,
                       coalesce(actor_name, actor_id) AS who, correlation_id
                  FROM platform.audit_event
                 WHERE target_id = ANY(:targets) OR correlation_id = ANY(:corrs)
                 ORDER BY occurred_at, id LIMIT :lim""")
                .param("targets", targetIds.toArray(String[]::new))
                .param("corrs", correlationIds.stream().map(UUID::fromString).toArray(UUID[]::new))
                .param("lim", limit)
                .query((rs, n) -> new TimelineEntry(rs.getTimestamp("occurred_at").toInstant(), "HUB",
                        "AUDIT", "audit:" + rs.getLong("id"),
                        rs.getString("action") + " on " + rs.getString("target_type") + " " + rs.getString("target_id")
                                + ("USER".equals(rs.getString("actor_type")) ? " by " + rs.getString("who") : ""),
                        rs.getString("outcome"), rs.getString("correlation_id")))
                .list();
    }
}
