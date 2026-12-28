package dev.syncbridge.salesforce.adapter.persistence;

import dev.syncbridge.salesforce.domain.ApiUsage;
import dev.syncbridge.salesforce.domain.GovernorState;
import dev.syncbridge.salesforce.domain.Lane;
import dev.syncbridge.salesforce.port.ApiBudgetRepository;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumMap;
import java.util.Map;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
public class JdbcApiBudgetRepository implements ApiBudgetRepository {

    private static final String REFILLED =
            "least(b.capacity, b.tokens + extract(epoch FROM now() - b.updated_at) * b.refill_per_second)";
    private static final String GLOBAL_COLUMNS = "state, paused_until, paused_until <= now() AS expired, "
            + "share_percent, observed_used, observed_max";
    private final JdbcClient jdbc;

    public JdbcApiBudgetRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<GovernorState> acquire(Lane lane, int cost, boolean probe) {
        String gate = probe
                ? "NOT (g.state = 'LIMIT_PAUSED' AND g.paused_until > now())"
                : """
                  (g.state = 'NORMAL' OR (b.lane = 'LIVE' AND (g.state = 'LIVE_ONLY'
                       OR (g.state = 'LIMIT_PAUSED' AND g.paused_until <= now()))))""";
        return jdbc.sql("""
                UPDATE salesforce.api_budget b
                   SET tokens = %s - :cost, updated_at = now()
                  FROM salesforce.api_budget g
                 WHERE b.lane = :lane AND g.lane = 'GLOBAL' AND %s >= :cost
                   AND %s
                RETURNING g.state""".formatted(REFILLED, REFILLED, gate))
                .param("lane", lane.name()).param("cost", cost)
                .query(String.class).optional().map(GovernorState::valueOf);
    }

    @Override
    public Refusal refusal(Lane lane) {
        return jdbc.sql("SELECT g.state, coalesce(g.paused_until <= now(), false) AS expired, " + REFILLED
                        + " AS tokens, b.refill_per_second FROM salesforce.api_budget b, salesforce.api_budget g"
                        + " WHERE b.lane = :lane AND g.lane = 'GLOBAL'")
                .param("lane", lane.name())
                .query((rs, n) -> new Refusal(GovernorState.valueOf(rs.getString("state")), rs.getBoolean("expired"),
                        rs.getDouble("tokens"), rs.getDouble("refill_per_second"))).single();
    }

    @Override
    public Map<Lane, Double> tokens() {
        Map<Lane, Double> tokens = new EnumMap<>(Lane.class);
        jdbc.sql("SELECT b.lane, " + REFILLED + " AS tokens FROM salesforce.api_budget b WHERE b.lane <> 'GLOBAL'")
                .query((rs, n) -> tokens.put(Lane.valueOf(rs.getString("lane")), rs.getDouble("tokens"))).list();
        return tokens;
    }

    @Override
    public Global global() {
        return jdbc.sql("SELECT " + GLOBAL_COLUMNS + " FROM salesforce.api_budget WHERE lane = 'GLOBAL'")
                .query(JdbcApiBudgetRepository::toGlobal).single();
    }

    @Override
    public Global lockGlobal() {
        return jdbc.sql("SELECT " + GLOBAL_COLUMNS + " FROM salesforce.api_budget WHERE lane = 'GLOBAL' FOR UPDATE")
                .query(JdbcApiBudgetRepository::toGlobal).single();
    }

    @Override
    public void observed(ApiUsage usage, GovernorState state) {
        jdbc.sql("""
                UPDATE salesforce.api_budget
                   SET observed_used = :used, observed_max = :max, observed_at = now(), state = :state,
                       paused_until = CASE WHEN :state = 'LIMIT_PAUSED' THEN paused_until END, updated_at = now()
                 WHERE lane = 'GLOBAL'""")
                .param("used", usage.used()).param("max", usage.max()).param("state", state.name()).update();
    }

    @Override
    public void refill(Map<Lane, Double> perSecond) {
        perSecond.forEach((lane, rate) -> jdbc.sql("""
                UPDATE salesforce.api_budget b
                   SET tokens = %s, refill_per_second = round(CAST(:rate AS numeric), 6), updated_at = now()
                 WHERE b.lane = :lane""".formatted(REFILLED))
                .param("rate", rate).param("lane", lane.name()).update());
    }

    @Override
    public Instant pause(Duration pause) {
        return jdbc.sql("""
                UPDATE salesforce.api_budget
                   SET state = 'LIMIT_PAUSED', paused_until = now() + make_interval(secs => :secs), updated_at = now()
                 WHERE lane = 'GLOBAL'
                RETURNING paused_until""")
                .param("secs", pause.toMillis() / 1000.0).query(Timestamp.class).single().toInstant();
    }

    @Override
    public boolean endExpiredPause(GovernorState next) {
        return jdbc.sql("""
                UPDATE salesforce.api_budget SET state = :next, paused_until = NULL, updated_at = now()
                 WHERE lane = 'GLOBAL' AND state = 'LIMIT_PAUSED' AND paused_until <= now()""")
                .param("next", next.name()).update() == 1;
    }

    private static Global toGlobal(ResultSet rs, int n) throws SQLException {
        Timestamp until = rs.getTimestamp("paused_until");
        return new Global(GovernorState.valueOf(rs.getString("state")), until == null ? null : until.toInstant(),
                rs.getBoolean("expired"), rs.getInt("share_percent"), (Integer) rs.getObject("observed_used"),
                (Integer) rs.getObject("observed_max"));
    }
}
