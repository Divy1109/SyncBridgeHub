package dev.syncbridge.salesforce.adapter.persistence;

import dev.syncbridge.salesforce.port.ConsoleCharges;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class JdbcConsoleCharges implements ConsoleCharges {
    private final JdbcClient jdbc;

    JdbcConsoleCharges(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public int reserve(String org, UUID request) {
        // Serialize count and insert per org under READ COMMITTED. Only non-expired charges count.
        jdbc.sql("SELECT pg_advisory_xact_lock(21907, hashtext(:org))").param("org", org)
                .query((rs, n) -> true).single();
        jdbc.sql("DELETE FROM salesforce.console_charge WHERE org_id=:org AND charged_at <= clock_timestamp() - interval '24 hours'")
                .param("org", org).update();
        int used = jdbc.sql("SELECT count(*) FROM salesforce.console_charge WHERE org_id=:org")
                .param("org", org).query(Integer.class).single();
        if (used >= 1000 || jdbc.sql("""
                INSERT INTO salesforce.console_charge (org_id, request_id)
                VALUES (:org, :request) ON CONFLICT DO NOTHING""")
                .param("org", org).param("request", request).update() != 1) {
            return -1;
        }
        return 999 - used;
    }

    @Override
    public void release(String org, UUID request) {
        jdbc.sql("DELETE FROM salesforce.console_charge WHERE org_id=:org AND request_id=:request AND NOT reported")
                .param("org", org).param("request", request).update();
    }

    @Override
    public boolean report(String org, UUID request) {
        return jdbc.sql("""
                UPDATE salesforce.console_charge SET reported=true
                 WHERE org_id=:org AND request_id=:request AND NOT reported
                   AND charged_at > clock_timestamp() - interval '2 minutes'""")
                .param("org", org).param("request", request).update() == 1;
    }
}
