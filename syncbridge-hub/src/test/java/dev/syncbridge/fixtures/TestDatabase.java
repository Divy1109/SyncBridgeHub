package dev.syncbridge.fixtures;

import java.nio.file.Path;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.MountableFile;

/**
 * One PostgreSQL 17 container per test JVM (T-1.5), started on first use and initialised with the same role
 * script as production ({@code deploy/db/init-roles.sql}). Passwords are test-only constants.
 */
public final class TestDatabase {

    public static final String MIGRATOR = "syncbridge_migrator";
    public static final String APP = "syncbridge_app";
    public static final String RETENTION = "syncbridge_retention";
    public static final String TEST_PASSWORD_MIGRATOR = "migrator-test-only";
    public static final String TEST_PASSWORD_APP = "app-test-only";
    public static final String TEST_PASSWORD_RETENTION = "retention-test-only";

    private static final Path DEPLOY_DB = Path.of("..", "deploy", "db").toAbsolutePath().normalize();

    @SuppressWarnings("resource")
    private static final PostgreSQLContainer CONTAINER = new PostgreSQLContainer("postgres:17-alpine")
            .withEnv("SB_MIGRATOR_PASSWORD", TEST_PASSWORD_MIGRATOR)
            .withEnv("SB_APP_PASSWORD", TEST_PASSWORD_APP)
            .withEnv("SB_RETENTION_PASSWORD", TEST_PASSWORD_RETENTION)
            .withEnv("SB_ERP_PASSWORD", "erp-test-only")
            .withCopyFileToContainer(MountableFile.forHostPath(DEPLOY_DB.resolve("init-roles.sql")), "/sb-init/init-roles.sql")
            .withCopyFileToContainer(MountableFile.forHostPath(DEPLOY_DB.resolve("run-init-roles.sh"), 0755),
                    "/docker-entrypoint-initdb.d/10-run-init-roles.sh")
            .withCommand("postgres", "-c", "max_connections=200", "-c", "fsync=off");

    private TestDatabase() {
    }

    public static synchronized PostgreSQLContainer container() {
        if (!CONTAINER.isRunning()) {
            CONTAINER.start();
        }
        return CONTAINER;
    }

    /** JDBC URL of the hub database {@code syncbridge} (not the container's default database). */
    public static String jdbcUrl() {
        PostgreSQLContainer c = container();
        return "jdbc:postgresql://" + c.getHost() + ":" + c.getMappedPort(5432) + "/syncbridge";
    }

    /** The host port PostgreSQL listens on (for a Toxiproxy proxy in front of it). */
    public static int hostPort() {
        return container().getMappedPort(5432);
    }

    /** JDBC URL of the hub database reached through {@code http://host:port} (a proxy endpoint). */
    public static String jdbcUrlVia(String endpoint) {
        return "jdbc:postgresql://" + endpoint.replaceFirst("^http://", "") + "/syncbridge";
    }

    /** Admin URL for creating throw-away databases in tests that must start from empty. */
    public static String adminUrl(String database) {
        PostgreSQLContainer c = container();
        return "jdbc:postgresql://" + c.getHost() + ":" + c.getMappedPort(5432) + "/" + database;
    }

    /**
     * Statements that restore seeded rows of tables added by later migrations, as {@code table|sql}. Extended as
     * migrations add seeded tables (governor lanes, field policies).
     */
    static java.util.List<String> seedResetStatements() {
        return java.util.List.of("salesforce.api_budget|"
                + "UPDATE salesforce.api_budget SET share_percent = CASE lane WHEN 'GLOBAL' THEN 50 END,"
                + " state = CASE lane WHEN 'GLOBAL' THEN 'NORMAL' END, paused_until = NULL, observed_used = NULL,"
                + " observed_max = NULL, observed_at = NULL, hub_calls_window = 0, updated_at = now(), version = 0,"
                + " tokens = CASE lane WHEN 'LIVE' THEN 200 WHEN 'REPAIR' THEN 100 WHEN 'BACKFILL' THEN 50 END,"
                + " capacity = CASE lane WHEN 'LIVE' THEN 200 WHEN 'REPAIR' THEN 100 WHEN 'BACKFILL' THEN 50 END,"
                + " refill_per_second = CASE lane WHEN 'LIVE' THEN 0.347222 WHEN 'REPAIR' THEN 0.144676"
                + " WHEN 'BACKFILL' THEN 0.086806 END",
                "sync.field_policy|DELETE FROM sync.field_policy;"
                + " INSERT INTO sync.field_policy (entity, field_group, fields, strategy, source_of_truth, direction)"
                + " VALUES ('account', 'name', ARRAY['name'], 'SOURCE_OF_TRUTH', 'SALESFORCE', 'SF_TO_ERP'),"
                + " ('account', 'shipping_address', ARRAY['street', 'city', 'state', 'postal_code', 'country'],"
                + " 'LAST_WRITER_WINS', NULL, 'BIDIRECTIONAL'),"
                + " ('product', 'core', ARRAY['sku', 'name', 'active'], 'SOURCE_OF_TRUTH', 'ERP', 'ERP_TO_SF'),"
                + " ('price', 'list_price', ARRAY['currency', 'list_price_minor'], 'SOURCE_OF_TRUTH', 'ERP', 'ERP_TO_SF'),"
                + " ('opportunity', 'erp_status', ARRAY['erp_order_id', 'erp_order_status'], 'SOURCE_OF_TRUTH', 'ERP',"
                + " 'ERP_TO_SF')");
    }

    public static String adminUser() {
        return container().getUsername();
    }

    public static String adminPassword() {
        return container().getPassword();
    }
}
