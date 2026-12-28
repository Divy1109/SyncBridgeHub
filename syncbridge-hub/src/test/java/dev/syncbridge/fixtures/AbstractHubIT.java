package dev.syncbridge.fixtures;

import dev.syncbridge.SyncBridgeApplication;
import dev.syncbridge.sync.application.FieldPolicyService;
import java.time.Duration;
import java.time.Instant;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * Base class of hub component and repository tests (T-1.5): the real application context against PostgreSQL 17 and
 * ElasticMQ containers shared by the whole JVM, a {@link MutableClock}, and a clean database before each test.
 * Awaitility defaults: 10 s at most, 50 ms poll; tests never call {@code Thread.sleep}.
 */
@SpringBootTest(classes = SyncBridgeApplication.class, webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("test")
@Import(AbstractHubIT.TestClockConfig.class)
public abstract class AbstractHubIT {

    static {
        Awaitility.setDefaultTimeout(Duration.ofSeconds(10));
        Awaitility.setDefaultPollInterval(Duration.ofMillis(50));
    }

    @Autowired
    protected MutableClock clock;
    @Autowired
    private ObjectProvider<FieldPolicyService> fieldPolicies;

    @DynamicPropertySource
    static void infrastructure(DynamicPropertyRegistry r) {
        r.add("spring.datasource.url", TestDatabase::jdbcUrl);
        r.add("spring.datasource.username", () -> TestDatabase.APP);
        r.add("spring.datasource.password", () -> TestDatabase.TEST_PASSWORD_APP);
        r.add("syncbridge.retention.datasource.url", TestDatabase::jdbcUrl);
        r.add("syncbridge.retention.datasource.username", () -> TestDatabase.RETENTION);
        r.add("syncbridge.retention.datasource.password", () -> TestDatabase.TEST_PASSWORD_RETENTION);
        r.add("spring.flyway.url", TestDatabase::jdbcUrl);
        r.add("spring.flyway.user", () -> TestDatabase.MIGRATOR);
        r.add("spring.flyway.password", () -> TestDatabase.TEST_PASSWORD_MIGRATOR);
        r.add("spring.cloud.aws.sqs.endpoint", TestQueues::endpoint);
        // ops-api trust (ADR-0010) with key pairs generated in memory, so every context can be called over HTTP
        r.add("syncbridge.ops-api.expected-issuer", () -> OpsTokens.ORG_ID);
        r.add("syncbridge.ops-api.signing-cert-pem", () -> OpsTokens.publicPem(OpsTokens.CURRENT));
        r.add("syncbridge.ops-api.signing-cert-pem-next", () -> OpsTokens.publicPem(OpsTokens.NEXT));
        r.add("syncbridge.ops-api.status-cache", () -> "0s");
    }

    @BeforeEach
    void cleanState() {
        DatabaseCleaner.reset();
        TestQueues.purgeAll();
        // The field-policy cache expires on this clock, and every test sets the clock back to the same instant, so a
        // policy an earlier test cached would still look fresh (ConflictCaseIT after FieldPolicyIT, CI 20 Dec 2026).
        // Read once far ahead, so the cache reloads the reset table, then go back.
        clock.set(Instant.parse("2100-01-01T00:00:00Z"));
        fieldPolicies.ifAvailable(p -> p.find("account", "shipping_address"));
        clock.set(Instant.parse("2026-12-12T09:41:00Z"));
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class TestClockConfig {
        @Bean
        @Primary
        MutableClock mutableClock() {
            return new MutableClock(Instant.parse("2026-12-12T09:41:00Z"));
        }
    }
}
