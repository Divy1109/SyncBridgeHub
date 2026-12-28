package dev.syncbridge.fixtures;

import dev.syncbridge.ingest.application.ListenerSupervisor;
import dev.syncbridge.ingest.port.ChangeStream;
import dev.syncbridge.ingest.port.ChangeStreamHandler;
import dev.syncbridge.ingest.port.ChangeStreamPort;
import dev.syncbridge.ingest.port.StartPosition;
import dev.syncbridge.platform.api.ClockPort;
import dev.syncbridge.salesforce.adapter.pubsub.PubSubChangeStreams;
import dev.syncbridge.salesforce.application.SalesforceTokenProvider;
import dev.syncbridge.salesforce.domain.SalesforceSession;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;

/**
 * Listener tests (T-2.5): the real listener role against a fresh {@link FakePubSub} per test. The role does not start
 * with the context; each test starts and stops it. Short leases and back-off keep takeovers and reconnects fast.
 */
@TestPropertySource(properties = {
        "syncbridge.listener.enabled=true",
        "syncbridge.listener.auto-start=false",
        "syncbridge.listener.first-start=EARLIEST",
        "syncbridge.listener.lease-seconds=2",
        "syncbridge.listener.renew-interval=200ms",
        "syncbridge.listener.backoff-initial=50ms",
        "syncbridge.listener.backoff-max=200ms",
        "syncbridge.listener.db-retry-delays=20ms,20ms,20ms",
        "syncbridge.listener.seed=42"})
@Import(AbstractListenerIT.FakeStreamsConfig.class)
public abstract class AbstractListenerIT extends AbstractHubIT {

    static final Instant T0 = Instant.parse("2026-12-12T09:41:00Z");
    private static volatile FakePubSub current;

    protected FakePubSub fake;
    @Autowired
    protected ListenerSupervisor listener;
    @Autowired
    protected JdbcClient jdbc;

    @BeforeEach
    void newFake() {
        fake = new FakePubSub();
        current = fake;
    }

    @AfterEach
    void stopListener() {
        listener.shutdown();
        fake.close();
    }

    protected long inboxCount(String channel) {
        return jdbc.sql("SELECT count(*) FROM messaging.inbox_event WHERE channel = :c").param("c", channel)
                .query(Long.class).single();
    }

    protected long duplicateCount() {
        return jdbc.sql("SELECT count(*) FROM messaging.inbox_duplicate").query(Long.class).single();
    }

    protected long checkpointReplay(String channel) {
        return jdbc.sql("SELECT replay_id FROM ingest.listener_checkpoint WHERE channel = :c").param("c", channel)
                .query((rs, n) -> FakePubSub.replayValue(rs.getBytes(1))).optional().orElse(-1L);
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class FakeStreamsConfig {

        /** Routes the listener's streams to the current test's fake, authenticated with a synthetic token. */
        @Bean
        @Primary
        ChangeStreamPort fakeChangeStreams() {
            ClockPort clock = new ClockPort() {
                @Override
                public Instant now() {
                    return T0;
                }

                @Override
                public Instant databaseNow() {
                    return T0;
                }
            };
            SalesforceTokenProvider tokens = new SalesforceTokenProvider(
                    () -> new SalesforceSession("test-token", "https://northwind.example.my.salesforce.com",
                            "00DJ0000000NwTrMAK", T0),
                    clock, Duration.ofMinutes(60), List.of(), d -> { }, new SimpleMeterRegistry());
            return new ChangeStreamPort() {
                @Override
                public ChangeStream subscribe(String channel, StartPosition start, int initialRequest,
                                              ChangeStreamHandler handler) {
                    return new PubSubChangeStreams(current.channel(), tokens)
                            .subscribe(channel, start, initialRequest, handler);
                }
            };
        }
    }
}
