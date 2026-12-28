package dev.syncbridge.platform.adapter.persistence;

import dev.syncbridge.platform.api.AuditEntry;
import dev.syncbridge.platform.port.AuditRepository;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class JdbcAuditRepository implements AuditRepository {

    private final JdbcClient jdbc;

    JdbcAuditRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void insert(AuditEntry e) {
        jdbc.sql("""
                INSERT INTO platform.audit_event (actor_type, actor_id, actor_name, actor_role, issuer, action, target_type,
                       target_id, reason, before, after, outcome, request_id, correlation_id)
                VALUES (:type, :id, :name, :role, :issuer, :action, :ttype, :tid, :reason, CAST(:before AS jsonb),
                        CAST(:after AS jsonb), :outcome, :request, :corr)""")
                .param("type", e.actor().type()).param("id", e.actor().id()).param("name", e.actor().name())
                .param("issuer", e.actor().issuer())
                .param("role", e.actor().role()).param("action", e.action()).param("ttype", e.targetType())
                .param("tid", e.targetId()).param("reason", e.reason()).param("before", e.beforeJson())
                .param("after", e.afterJson()).param("outcome", e.outcome()).param("request", e.requestId())
                .param("corr", e.correlationId()).update();
    }
}
