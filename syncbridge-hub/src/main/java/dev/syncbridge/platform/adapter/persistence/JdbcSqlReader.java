package dev.syncbridge.platform.adapter.persistence;

import dev.syncbridge.platform.api.SqlReader;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

@Repository
class JdbcSqlReader implements SqlReader {

    private final JdbcClient jdbc;
    private final ReadRows rows;

    JdbcSqlReader(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.rows = new ReadRows(json);
    }

    @Override
    public Query sql(String sql) {
        return new JdbcQuery(jdbc.sql(sql));
    }

    private final class JdbcQuery implements Query {
        private JdbcClient.StatementSpec spec;

        JdbcQuery(JdbcClient.StatementSpec spec) {
            this.spec = spec;
        }

        @Override
        public Query param(String name, @Nullable Object value) {
            spec = spec.param(name, value);
            return this;
        }

        @Override
        public Query params(Map<String, ?> params) {
            spec = spec.params(params);
            return this;
        }

        @Override
        public List<Map<String, Object>> list() {
            return spec.query(rows).list();
        }

        @Override
        public Map<String, Object> single() {
            return spec.query(rows).single();
        }

        @Override
        public Optional<Map<String, Object>> optional() {
            return spec.query(rows).optional();
        }
    }
}
