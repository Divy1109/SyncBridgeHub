package dev.syncbridge.salesforce.adapter.persistence;

import dev.syncbridge.salesforce.port.BudgetShareRepository;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class JdbcBudgetShareRepository implements BudgetShareRepository {

    private final JdbcClient jdbc;

    JdbcBudgetShareRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<Share> lockGlobal() {
        return jdbc.sql("SELECT share_percent, version FROM salesforce.api_budget WHERE lane = 'GLOBAL' FOR UPDATE")
                .query((rs, n) -> new Share(rs.getInt("share_percent"), rs.getLong("version"))).optional();
    }

    @Override
    public void setShare(int sharePercent) {
        jdbc.sql("""
                UPDATE salesforce.api_budget SET share_percent = :p, version = version + 1, updated_at = now()
                 WHERE lane = 'GLOBAL'""").param("p", sharePercent).update();
    }
}
