package dev.syncbridge.fixtures;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * An MD5 of every row of every hub table, per table, to prove a call wrote nothing (TS-028). Tables that background
 * jobs touch on their own (leases, the governor's budget, listener checkpoints) are left out.
 */
public final class DbFingerprint {

    private static final Set<String> MOVING = Set.of("platform.leader_lease", "salesforce.api_budget",
            "ingest.listener_checkpoint");

    private DbFingerprint() {
    }

    public static Map<String, String> take() {
        try (Connection c = DriverManager.getConnection(TestDatabase.jdbcUrl(), TestDatabase.MIGRATOR,
                TestDatabase.TEST_PASSWORD_MIGRATOR); Statement s = c.createStatement()) {
            List<String> tables = new ArrayList<>();
            try (ResultSet rs = s.executeQuery("""
                    SELECT table_schema || '.' || table_name FROM information_schema.tables
                     WHERE table_type = 'BASE TABLE'
                       AND table_schema IN ('platform','messaging','ingest','sync','saga','sfwriter','salesforce','recon')
                     ORDER BY 1""")) {
                while (rs.next()) {
                    tables.add(rs.getString(1));
                }
            }
            Map<String, String> out = new TreeMap<>();
            for (String t : tables) {
                if (MOVING.contains(t) || t.startsWith("platform.flyway")) {
                    continue;
                }
                try (ResultSet rs = s.executeQuery("SELECT count(*) || ':' || md5(coalesce(string_agg(x::text, '|' "
                        + "ORDER BY x::text), '')) FROM " + t + " x")) {
                    rs.next();
                    out.put(t, rs.getString(1));
                }
            }
            return out;
        } catch (SQLException e) {
            throw new IllegalStateException("Could not fingerprint the test database", e);
        }
    }
}
