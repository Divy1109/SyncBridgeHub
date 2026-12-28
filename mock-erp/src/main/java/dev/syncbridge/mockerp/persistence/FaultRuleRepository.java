package dev.syncbridge.mockerp.persistence;

import dev.syncbridge.mockerp.domain.FaultRule;
import dev.syncbridge.mockerp.domain.FaultType;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** ERP-10. Expiry is database time. */
@Repository
public class FaultRuleRepository {

    private final JdbcClient jdbc;

    public FaultRuleRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public FaultRule insert(String pattern, String method, FaultType type, double probability, int delayMs,
                            @Nullable Integer remainingCount, @Nullable Long ttlSeconds, @Nullable Long seed) {
        return jdbc.sql("""
                INSERT INTO erp.fault_rule (id, endpoint_pattern, http_method, fault_type, probability, delay_ms,
                       remaining_count, seed, active, expires_at)
                VALUES (:id, :p, :m, :t, :prob, :d, :rc, :seed, true,
                        CASE WHEN CAST(:ttl AS bigint) IS NULL THEN NULL
                             ELSE now() + make_interval(secs => CAST(:ttl AS bigint)) END)
                RETURNING *""")
                .param("id", UUID.randomUUID()).param("p", pattern).param("m", method).param("t", type.name())
                .param("prob", probability).param("d", delayMs).param("rc", remainingCount).param("seed", seed)
                .param("ttl", ttlSeconds).query(FaultRuleRepository::map).single();
    }

    /** Active, unexpired rules with uses left, oldest first. */
    public List<FaultRule> active() {
        return jdbc.sql("""
                SELECT * FROM erp.fault_rule
                 WHERE active AND (expires_at IS NULL OR expires_at > now())
                   AND (remaining_count IS NULL OR remaining_count > 0)
                 ORDER BY created_at, id""").query(FaultRuleRepository::map).list();
    }

    public List<FaultRule> all() {
        return jdbc.sql("SELECT * FROM erp.fault_rule ORDER BY created_at, id").query(FaultRuleRepository::map).list();
    }

    /** Uses the rule once; false when it ran out or expired meanwhile (concurrent requests). */
    public boolean consume(UUID id) {
        return jdbc.sql("""
                UPDATE erp.fault_rule
                   SET remaining_count = CASE WHEN remaining_count IS NULL THEN NULL ELSE remaining_count - 1 END
                 WHERE id = :id AND active AND (expires_at IS NULL OR expires_at > now())
                   AND (remaining_count IS NULL OR remaining_count > 0)""").param("id", id).update() == 1;
    }

    public void delete(UUID id) {
        jdbc.sql("DELETE FROM erp.fault_rule WHERE id = :id").param("id", id).update();
    }

    public void deleteAll() {
        jdbc.sql("DELETE FROM erp.fault_rule").update();
    }

    static FaultRule map(ResultSet rs, int n) throws SQLException {
        Timestamp exp = rs.getTimestamp("expires_at");
        return new FaultRule(rs.getObject("id", UUID.class), rs.getString("endpoint_pattern"),
                rs.getString("http_method"), FaultType.valueOf(rs.getString("fault_type")), rs.getDouble("probability"),
                rs.getInt("delay_ms"), (Integer) rs.getObject("remaining_count"), (Long) rs.getObject("seed"),
                rs.getBoolean("active"), rs.getTimestamp("created_at").toInstant(),
                exp == null ? null : exp.toInstant());
    }
}
