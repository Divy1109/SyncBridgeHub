package dev.syncbridge.platform;

import static org.assertj.core.api.Assertions.assertThat;

import dev.syncbridge.fixtures.HubProcess;
import dev.syncbridge.fixtures.TestDatabase;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;

/**
 * The one-shot {@code migrate} run (docs/10 §12, docs/19 §5; the deploy rollout runs it before every start): the
 * production jar, started with profiles {@code local,migrate} and only the database URL and passwords as Compose gives
 * them, applies every migration as {@code syncbridge_migrator}, starts no web server and ends with exit code 0. It runs
 * as its own process, as in the deploy, and so leaves nothing behind in the test JVM.
 */
class MigrateProfileIT {

    @Test // FC-38: a bean that needs the web stack stopped the migrate run (found by the T-7.4 local stack)
    void theMigrateRunAppliesEveryMigrationAndEndsWithExitCodeZero() throws Exception {
        String db = "migp_" + UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        try (Connection c = DriverManager.getConnection(TestDatabase.adminUrl("postgres"), TestDatabase.adminUser(),
                TestDatabase.adminPassword()); Statement s = c.createStatement()) {
            s.execute("CREATE DATABASE " + db + " OWNER " + TestDatabase.MIGRATOR);
            s.execute("GRANT CONNECT ON DATABASE " + db + " TO " + TestDatabase.APP + ", " + TestDatabase.RETENTION);
        }
        String url = TestDatabase.adminUrl(db);

        HubProcess.Exit run = HubProcess.runToExit("migrate", List.of("--spring.profiles.active=local,migrate"),
                Map.of("SB_DB_URL", url, "SB_DB_MIGRATOR_PASSWORD", TestDatabase.TEST_PASSWORD_MIGRATOR),
                Duration.ofMinutes(2));

        assertThat(run.code()).as(run.log()).isZero();
        assertThat(run.log()).contains("Started SyncBridgeApplication").doesNotContain("Tomcat started");
        JdbcClient app = JdbcClient.create(new SingleConnectionDataSource(url, TestDatabase.APP,
                TestDatabase.TEST_PASSWORD_APP, true));
        assertThat(app.sql("SELECT count(*) FROM platform.flow_control").query(Long.class).single()).isEqualTo(7L);
        assertThat(JdbcClient.create(new SingleConnectionDataSource(url, TestDatabase.MIGRATOR,
                TestDatabase.TEST_PASSWORD_MIGRATOR, true))
                .sql("SELECT count(*) FROM flyway_schema_history WHERE NOT success").query(Long.class).single())
                .isZero();
    }
}
