package dev.syncbridge.spike;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.awspring.cloud.sqs.annotation.SqsListener;
import io.awspring.cloud.sqs.listener.acknowledgement.Acknowledgement;
import io.awspring.cloud.sqs.operations.SqsTemplate;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.micrometer.cloudwatch2.CloudWatchConfig;
import io.micrometer.cloudwatch2.CloudWatchMeterRegistry;
import io.micrometer.core.instrument.Clock;
import java.sql.Connection;
import java.sql.ResultSet;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import javax.sql.DataSource;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.messaging.handler.annotation.Payload;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;
import org.testcontainers.postgresql.PostgreSQLContainer;
import software.amazon.awssdk.services.cloudwatch.CloudWatchAsyncClient;
import software.amazon.awssdk.services.sqs.SqsAsyncClient;
import software.amazon.awssdk.services.sqs.model.QueueAttributeName;

/**
 * T-1.2 spike (docs/09 §10), checks 1, 2, 3, 5, 6 on Spring Boot 4.2: Spring Cloud AWS SQS listener with manual
 * acknowledgement against ElasticMQ FIFO, resilience4j-spring-boot4 auto-configuration, Flyway on PostgreSQL 17,
 * Testcontainers 2.x, Micrometer CloudWatch registry construction (no AWS call).
 */
@Testcontainers
@SpringBootTest(classes = SpringCloudAwsAndLibrariesSpikeIT.SpikeApp.class, properties = {
        "spring.flyway.enabled=false",
        "spring.cloud.aws.region.static=ap-south-1",
        "spring.cloud.aws.credentials.access-key=local",
        "spring.cloud.aws.credentials.secret-key=local",
        "spring.cloud.aws.parameterstore.enabled=false",
        "management.cloudwatch.metrics.export.enabled=false"
})
class SpringCloudAwsAndLibrariesSpikeIT {

    static final String QUEUE = "spike-commands.fifo";

    @Container
    @ServiceConnection
    static PostgreSQLContainer postgres = new PostgreSQLContainer("postgres:17-alpine");

    @Container
    static GenericContainer<?> elasticmq = new GenericContainer<>("softwaremill/elasticmq-native:1.6.14")
            .withExposedPorts(9324).waitingFor(Wait.forListeningPort());

    @DynamicPropertySource
    static void sqs(DynamicPropertyRegistry r) {
        r.add("spring.cloud.aws.sqs.endpoint", () -> "http://" + elasticmq.getHost() + ":" + elasticmq.getMappedPort(9324));
    }

    @SpringBootApplication
    static class SpikeApp {
        @Bean
        ReceivedMessages received() {
            return new ReceivedMessages();
        }

        @Bean
        SpikeListener spikeListener(ReceivedMessages received) {
            return new SpikeListener(received);
        }

        @Bean
        static QueueCreator queueCreator() {
            return new QueueCreator();
        }
    }

    static class QueueCreator implements org.springframework.beans.factory.config.BeanFactoryPostProcessor {
        @Override
        public void postProcessBeanFactory(org.springframework.beans.factory.config.ConfigurableListableBeanFactory bf) {
            try (SqsAsyncClient c = SqsAsyncClient.builder()
                    .endpointOverride(java.net.URI.create("http://" + elasticmq.getHost() + ":" + elasticmq.getMappedPort(9324)))
                    .region(software.amazon.awssdk.regions.Region.AP_SOUTH_1)
                    .credentialsProvider(software.amazon.awssdk.auth.credentials.StaticCredentialsProvider.create(
                            software.amazon.awssdk.auth.credentials.AwsBasicCredentials.create("local", "local")))
                    .build()) {
                c.createQueue(b -> b.queueName(QUEUE).attributes(Map.of(
                        QueueAttributeName.FIFO_QUEUE, "true",
                        QueueAttributeName.CONTENT_BASED_DEDUPLICATION, "false"))).join();
            }
        }
    }

    static class ReceivedMessages {
        final List<String> bodies = new CopyOnWriteArrayList<>();
    }

    static class SpikeListener {
        private final ReceivedMessages received;

        SpikeListener(ReceivedMessages received) {
            this.received = received;
        }

        @SqsListener(value = QUEUE, acknowledgementMode = "MANUAL")
        void onMessage(@Payload String body, Acknowledgement ack) {
            received.bodies.add(body);
            ack.acknowledge();
        }
    }

    @Autowired SqsTemplate sqsTemplate;
    @Autowired ReceivedMessages received;
    @Autowired CircuitBreakerRegistry circuitBreakerRegistry;
    @Autowired DataSource dataSource;

    @Test
    void fifoMessagesArriveInGroupOrderWithManualAck() {
        for (int i = 1; i <= 3; i++) {
            int n = i;
            sqsTemplate.send(to -> to.queue(QUEUE).payload("m" + n).messageGroupId("order:1").messageDeduplicationId("d" + n));
        }
        await().atMost(Duration.ofSeconds(20)).until(() -> received.bodies.size() == 3);
        assertThat(received.bodies).containsExactly("m1", "m2", "m3");
    }

    @Test
    void resilience4jRegistryIsAutoConfigured() {
        assertThat(circuitBreakerRegistry.circuitBreaker("spike").getState().name()).isEqualTo("CLOSED");
    }

    @Test
    void flywayMigratesOnPostgres17() throws Exception {
        Flyway flyway = Flyway.configure().dataSource(dataSource).locations("classpath:spike/db").load();
        assertThat(flyway.migrate().migrationsExecuted).isEqualTo(1);
        try (Connection c = dataSource.getConnection(); ResultSet rs = c.createStatement().executeQuery("show server_version")) {
            rs.next();
            assertThat(rs.getString(1)).startsWith("17");
        }
    }

    @Test
    void cloudWatchRegistryConstructsOnThisClasspath() {
        CloudWatchConfig cfg = new CloudWatchConfig() {
            @Override public String get(String key) { return null; }
            @Override public String namespace() { return "SyncBridge"; }
            @Override public boolean enabled() { return false; }
        };
        CloudWatchMeterRegistry registry = new CloudWatchMeterRegistry(cfg, Clock.SYSTEM,
                CloudWatchAsyncClient.builder().region(software.amazon.awssdk.regions.Region.AP_SOUTH_1)
                        .credentialsProvider(software.amazon.awssdk.auth.credentials.AnonymousCredentialsProvider.create()).build());
        registry.counter("syncbridge.spike.count").increment();
        assertThat(registry.find("syncbridge.spike.count").counter()).isNotNull();
        registry.close();
    }
}
