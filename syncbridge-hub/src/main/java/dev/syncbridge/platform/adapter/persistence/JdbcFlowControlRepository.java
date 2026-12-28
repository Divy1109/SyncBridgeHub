package dev.syncbridge.platform.adapter.persistence;

import dev.syncbridge.platform.api.FlowState;
import dev.syncbridge.platform.domain.FlowId;
import dev.syncbridge.platform.port.FlowControlRepository;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class JdbcFlowControlRepository implements FlowControlRepository {

    private static final String COLUMNS = "flow_id, state, reason, changed_by, changed_at, version";
    private final JdbcClient jdbc;

    JdbcFlowControlRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public List<FlowState> findAll() {
        return jdbc.sql("SELECT " + COLUMNS + " FROM platform.flow_control ORDER BY flow_id").query(this::map).list();
    }

    @Override
    public Optional<FlowState> find(FlowId flow) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM platform.flow_control WHERE flow_id = :id")
                .param("id", flow.id()).query(this::map).optional();
    }

    @Override
    public Optional<FlowState> update(FlowId flow, boolean running, @Nullable String reason, String changedBy,
                                      long expectedVersion) {
        return jdbc.sql("""
                UPDATE platform.flow_control
                   SET state = :state, reason = :reason, changed_by = :by, changed_at = now(), version = version + 1
                 WHERE flow_id = :id AND version = :version
                RETURNING """ + " " + COLUMNS)
                .param("state", running ? "RUNNING" : "PAUSED").param("reason", reason).param("by", changedBy)
                .param("id", flow.id()).param("version", expectedVersion).query(this::map).optional();
    }

    private FlowState map(ResultSet rs, int row) throws SQLException {
        return new FlowState(FlowId.fromId(rs.getString("flow_id")), "RUNNING".equals(rs.getString("state")),
                rs.getString("reason"), rs.getString("changed_by"), rs.getTimestamp("changed_at").toInstant(),
                rs.getLong("version"));
    }
}
