package dev.syncbridge.sync.adapter.persistence;

import dev.syncbridge.sync.domain.Direction;
import dev.syncbridge.sync.domain.FieldPolicy;
import dev.syncbridge.sync.domain.Side;
import dev.syncbridge.sync.domain.Strategy;
import dev.syncbridge.sync.port.FieldPolicyRepository;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class JdbcFieldPolicyRepository implements FieldPolicyRepository {

    private static final String COLUMNS = "entity, field_group, fields, strategy, source_of_truth, direction,"
            + " skew_tolerance_ms, enabled, version";
    private final JdbcClient jdbc;

    JdbcFieldPolicyRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public List<FieldPolicy> findAll() {
        return jdbc.sql("SELECT " + COLUMNS + " FROM sync.field_policy ORDER BY entity, field_group")
                .query(JdbcFieldPolicyRepository::map).list();
    }

    @Override
    public Optional<FieldPolicy> update(FieldPolicy p, long expectedVersion, String updatedBy) {
        return jdbc.sql("UPDATE sync.field_policy"
                        + " SET strategy = :strategy, source_of_truth = :source, direction = :direction,"
                        + " skew_tolerance_ms = :tolerance, enabled = :enabled, version = version + 1,"
                        + " updated_by = :by, updated_at = now()"
                        + " WHERE entity = :entity AND field_group = :group AND version = :expected"
                        + " RETURNING " + COLUMNS)
                .param("strategy", p.strategy().name())
                .param("source", p.sourceOfTruth() == null ? null : p.sourceOfTruth().name())
                .param("direction", p.direction().name()).param("tolerance", (int) p.skewTolerance().toMillis())
                .param("enabled", p.enabled()).param("by", updatedBy).param("entity", p.entity())
                .param("group", p.fieldGroup()).param("expected", expectedVersion)
                .query(JdbcFieldPolicyRepository::map).optional();
    }

    private static FieldPolicy map(ResultSet rs, int n) throws SQLException {
        String source = rs.getString("source_of_truth");
        return new FieldPolicy(rs.getString("entity"), rs.getString("field_group"),
                Arrays.asList((String[]) rs.getArray("fields").getArray()), Strategy.valueOf(rs.getString("strategy")),
                source == null ? null : Side.valueOf(source), Direction.valueOf(rs.getString("direction")),
                Duration.ofMillis(rs.getInt("skew_tolerance_ms")), rs.getBoolean("enabled"), rs.getLong("version"));
    }
}
