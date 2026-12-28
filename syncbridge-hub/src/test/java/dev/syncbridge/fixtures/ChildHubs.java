package dev.syncbridge.fixtures;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.post;

import com.github.tomakehurst.wiremock.WireMockServer;
import java.security.KeyPairGenerator;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;

/**
 * Starts {@link HubProcess}es in the consumer, writer and relay roles against the test containers, the {@link FakeErp}
 * and the {@code "salesforce"} WireMock, with leases and timeouts scaled for tests. Secrets (all generated or test-only)
 * go by environment, never on the command line.
 */
public final class ChildHubs {

    private static final String PEM = generatePem();

    private ChildHubs() {
    }

    public static HubProcess start(String name, String jdbcUrl, FakeErp erp, WireMockServer sf, String... extra) {
        return start(name, jdbcUrl, erp, sf, Map.of(), extra);
    }

    /**
     * As {@link #start(String, String, FakeErp, WireMockServer, String...)}; an {@code extra} {@code --key=value}
     * replaces the default of the same key (so {@code --spring.profiles.active=…} picks the roles), and {@code env}
     * adds environment variables.
     */
    public static HubProcess start(String name, String jdbcUrl, FakeErp erp, WireMockServer sf, Map<String, String> env,
                                   String... extra) {
        sf.stubFor(post("/services/oauth2/token").willReturn(aResponse().withStatus(200)
                .withHeader("Content-Type", "application/json").withBody("""
                        {"access_token":"child-hub-token","instance_url":"%s","token_type":"Bearer",
                         "id":"%s/id/00DJ0000000NwTrMAK/005J0000000NwTrIAK","issued_at":"1765532460000"}"""
                        .formatted(sf.baseUrl(), sf.baseUrl()))));
        List<String> args = new ArrayList<>(List.of(
                "--spring.profiles.active=consumer,writer,relay",
                "--server.port=0", "--management.server.port=0",
                "--spring.datasource.url=" + jdbcUrl,
                "--spring.datasource.username=" + TestDatabase.APP,
                "--spring.datasource.hikari.connection-timeout=2000",
                "--spring.flyway.url=" + jdbcUrl,
                "--spring.flyway.user=" + TestDatabase.MIGRATOR,
                "--spring.cloud.aws.sqs.endpoint=" + TestQueues.endpoint(),
                "--spring.cloud.aws.credentials.access-key=local",
                "--spring.cloud.aws.credentials.secret-key=local",
                "--syncbridge.erp.base-url=" + erp.baseUrl(),
                "--syncbridge.erp.commands.wait-seconds=1",
                "--syncbridge.erp.commands.retry-delays=1s",
                "--syncbridge.sync.integration-user-id=005J0000009SyncAAA",
                "--syncbridge.salesforce.login-url=" + sf.baseUrl(),
                "--syncbridge.salesforce.client-id=test-consumer-key",
                "--syncbridge.salesforce.username=integration@northwind.example.com",
                "--syncbridge.inbox.claim-lease=3s",
                "--syncbridge.relay.lease=3s",
                "--syncbridge.writer.lease=3s",
                "--syncbridge.writer.poll=100ms",
                "--syncbridge.saga.sweeper.interval=1s",
                "--syncbridge.governor.refresh.enabled=false",
                "--logging.level.root=WARN", "--logging.level.dev.syncbridge=INFO"));
        for (String e : extra) {
            String key = e.contains("=") ? e.substring(0, e.indexOf('=') + 1) : e;
            args.removeIf(a -> a.startsWith(key));
            args.add(e);
        }
        Map<String, String> environment = new java.util.HashMap<>(Map.of(
                "SB_DB_APP_PASSWORD", TestDatabase.TEST_PASSWORD_APP,
                "SB_DB_MIGRATOR_PASSWORD", TestDatabase.TEST_PASSWORD_MIGRATOR,
                "ERP_API_KEY", "test-only-erp-key",
                "SYNCBRIDGE_SALESFORCE_PRIVATEKEYPEM", PEM));
        environment.putAll(env);
        return HubProcess.start(name, args, environment);
    }

    private static String generatePem() {
        try {
            KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
            g.initialize(2048);
            return "-----BEGIN PRIVATE KEY-----\n" + Base64.getMimeEncoder(64, "\n".getBytes())
                    .encodeToString(g.generateKeyPair().getPrivate().getEncoded()) + "\n-----END PRIVATE KEY-----\n";
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
