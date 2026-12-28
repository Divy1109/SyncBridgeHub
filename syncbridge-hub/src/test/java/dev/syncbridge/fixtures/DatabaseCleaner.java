package dev.syncbridge.fixtures;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/**
 * Resets the hub database between tests by truncating work tables as the migrator (docs/17 §3: truncate, do not rely
 * on rollbacks). Seeded control tables are reset to their seed state instead of truncated.
 */
public final class DatabaseCleaner {

    private static final Set<String> SEEDED = Set.of("platform.flow_control", "salesforce.api_budget", "sync.field_policy");

    private DatabaseCleaner() {
    }

    public static void reset() {
        try (Connection c = DriverManager.getConnection(TestDatabase.jdbcUrl(), TestDatabase.MIGRATOR,
                TestDatabase.TEST_PASSWORD_MIGRATOR); Statement s = c.createStatement()) {
            List<String> tables = new ArrayList<>();
            try (ResultSet rs = s.executeQuery("""
                    SELECT table_schema || '.' || table_name FROM information_schema.tables
                     WHERE table_type = 'BASE TABLE'
                       AND table_schema IN ('platform','messaging','ingest','sync','saga','sfwriter','salesforce','recon')""")) {
                while (rs.next()) {
                    tables.add(rs.getString(1));
                }
            }
            List<String> truncate = tables.stream().filter(t -> !SEEDED.contains(t)).toList();
            if (!truncate.isEmpty()) {
                s.execute("TRUNCATE " + String.join(", ", truncate) + " RESTART IDENTITY CASCADE");
            }
            s.execute("UPDATE platform.flow_control SET state = 'RUNNING', reason = NULL, changed_by = 'migration', version = 0");
            for (String extra : TestDatabase.seedResetStatements()) {
                if (tables.contains(extra.split("\\|")[0])) {
                    s.execute(extra.split("\\|")[1]);
                }
            }
        } catch (SQLException e) {
            throw new IllegalStateException("Could not reset the test database", e);
        }
    }
}
