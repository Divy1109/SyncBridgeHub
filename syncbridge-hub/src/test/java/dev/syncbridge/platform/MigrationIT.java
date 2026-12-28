package dev.syncbridge.platform;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.syncbridge.fixtures.TestDatabase;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.UUID;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.output.MigrateResult;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

/**
 * T-1.3: every hub migration applies from an empty database as {@code syncbridge_migrator}, and the runtime
 * role gets exactly the documented privileges (docs/10 §2, §12).
 */
class MigrationIT {

    static String url;

    @BeforeAll
    static void freshDatabase() throws SQLException {
        String db = "mig_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        try (Connection c = DriverManager.getConnection(TestDatabase.adminUrl("postgres"), TestDatabase.adminUser(),
                TestDatabase.adminPassword()); Statement s = c.createStatement()) {
            s.execute("CREATE DATABASE " + db + " OWNER " + TestDatabase.MIGRATOR);
            s.execute("GRANT CONNECT ON DATABASE " + db + " TO " + TestDatabase.APP + ", " + TestDatabase.RETENTION);
        }
        url = TestDatabase.adminUrl(db);
    }

    static MigrateResult migrate() {
        return Flyway.configure().dataSource(url, TestDatabase.MIGRATOR, TestDatabase.TEST_PASSWORD_MIGRATOR)
                .locations("classpath:db/migration").load().migrate();
    }

    static JdbcClient as(String user, String password) {
        return JdbcClient.create(new SingleConnectionDataSource(url, user, password, true));
    }

    @Test
    void allMigrationsApplyFromEmptyAndSeedSevenFlows() {
        MigrateResult result = migrate();
        assertThat(result.success).isTrue();
        assertThat(result.migrationsExecuted).isGreaterThanOrEqualTo(3);

        JdbcClient app = as(TestDatabase.APP, TestDatabase.TEST_PASSWORD_APP);
        assertThat(app.sql("SELECT count(*) FROM platform.flow_control WHERE state = 'RUNNING'").query(Long.class).single())
                .isEqualTo(7L);
        assertThat(app.sql("SHOW lock_timeout").query(String.class).single()).isEqualTo("2s");

        // INV-11: the application can append audit rows but never change or delete them.
        app.sql("""
                INSERT INTO platform.audit_event (actor_type, action, target_type, target_id, outcome)
                VALUES ('SYSTEM', 'MIGRATION_CHECK', 'test', '1', 'SUCCEEDED')""").update();
        assertThatThrownBy(() -> app.sql("UPDATE platform.audit_event SET reason = 'x'").update())
                .rootCause().hasMessageContaining("permission denied");
        assertThatThrownBy(() -> app.sql("DELETE FROM platform.audit_event").update())
                .rootCause().hasMessageContaining("permission denied");
        // A paused flow needs a reason (ENT-17 check).
        assertThatThrownBy(() -> app.sql("UPDATE platform.flow_control SET state = 'PAUSED' WHERE flow_id = 'sf-write'").update())
                .rootCause().hasMessageContaining("ck_flow_paused_reason");
    }
}
