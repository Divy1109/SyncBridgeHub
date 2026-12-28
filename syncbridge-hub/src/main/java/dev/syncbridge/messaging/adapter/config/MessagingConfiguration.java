package dev.syncbridge.messaging.adapter.config;

import dev.syncbridge.messaging.api.InboxClaimer;
import dev.syncbridge.messaging.api.MessageFailureRecorder;
import dev.syncbridge.messaging.application.DefaultInboxClaimer;
import dev.syncbridge.messaging.port.InboxClaimRepository;
import dev.syncbridge.messaging.adapter.sqs.SqsQueuePublisher;
import dev.syncbridge.messaging.api.Destination;
import dev.syncbridge.messaging.application.OutboxClaims;
import dev.syncbridge.messaging.application.OutboxRelay;
import dev.syncbridge.messaging.application.RelaySettings;
import dev.syncbridge.messaging.port.QueuePublisher;
import dev.syncbridge.platform.api.InstanceId;
import dev.syncbridge.platform.api.LoopHeartbeats;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.SmartLifecycle;
import software.amazon.awssdk.services.sqs.SqsAsyncClient;
import dev.syncbridge.messaging.adapter.sqs.SqsQueueDepths;
import dev.syncbridge.messaging.api.QueueDepths;
import dev.syncbridge.messaging.adapter.sqs.DlqIngestor;
import dev.syncbridge.messaging.application.DlqIngestService;
import dev.syncbridge.messaging.port.DlqRepository;
import dev.syncbridge.platform.api.LeaseService;
import java.util.List;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({MessagingProperties.class, RelayProperties.class, QueueProperties.class,
        DlqProperties.class})
class MessagingConfiguration {

    @Bean
    QueuePublisher queuePublisher(SqsAsyncClient sqs, QueueProperties q, RelayProperties r) {
        return new SqsQueuePublisher(sqs, Map.of(Destination.ERP_COMMANDS, q.erpCommands(),
                Destination.ERP_EVENTS, q.erpEvents()), r.sendTimeout());
    }

    @Bean
    QueueDepths queueDepths(SqsAsyncClient sqs, QueueProperties q) {
        return new SqsQueueDepths(sqs, q.erpCommands(), q.erpEvents());
    }

    static RelaySettings settings(RelayProperties r) {
        return new RelaySettings(r.batchSize(), r.lease(), Duration.ofMillis(r.pollMillis()),
                Duration.ofMillis(r.idleMaxMillis()), r.retryInitial(), r.retryMax());
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(name = "syncbridge.relay.enabled", havingValue = "true")
    static class RelayConfiguration {

        @Bean(destroyMethod = "shutdownNow")
        ScheduledExecutorService relayScheduler() {
            return Executors.newSingleThreadScheduledExecutor(Thread.ofVirtual().name("relay").factory());
        }

        @Bean
        OutboxRelay outboxRelay(OutboxClaims claims, QueuePublisher publisher, RelayProperties r, InstanceId instance,
                                MeterRegistry meters, LoopHeartbeats heartbeats) {
            return new OutboxRelay(claims, publisher, settings(r), instance.value() + "#relay", meters, heartbeats);
        }

        @Bean
        SmartLifecycle relayLifecycle(OutboxRelay relay, ScheduledExecutorService relayScheduler, RelayProperties r) {
            return new SmartLifecycle() {
                private volatile boolean running;

                @Override
                public boolean isAutoStartup() {
                    return r.autoStart();
                }

                @Override
                public void start() {
                    relay.start(relayScheduler);
                    running = true;
                }

                @Override
                public void stop() {
                    relay.stop();
                    running = false;
                }

                @Override
                public boolean isRunning() {
                    return running;
                }
            };
        }
    }

    @Bean
    dev.syncbridge.messaging.api.InboxActivity inboxActivity(dev.syncbridge.messaging.port.InboxRepository rows) {
        return new dev.syncbridge.messaging.application.DefaultInboxActivity(rows);
    }

    @Bean
    dev.syncbridge.messaging.api.InboxFetchQueue inboxFetchQueue(
            dev.syncbridge.messaging.port.InboxFetchRepository rows) {
        return new dev.syncbridge.messaging.application.DefaultInboxFetchQueue(rows);
    }

    @Bean
    InboxClaimer inboxClaimer(InboxClaimRepository repository, MessageFailureRecorder failures, MessagingProperties p) {
        return new DefaultInboxClaimer(repository, failures, p.retryDelays(), p.maxAttempts());
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(name = "syncbridge.dlq.ingestor.enabled", havingValue = "true")
    static class DlqIngestorConfiguration {

        @Bean
        DlqIngestor dlqIngestor(SqsAsyncClient sqs, DlqIngestService ingest, DlqRepository dlq, LeaseService leases,
                                MeterRegistry meters, QueueProperties q, DlqProperties p) {
            DlqProperties.Ingestor i = p.ingestor();
            return new DlqIngestor(sqs, ingest, dlq, leases, meters, new DlqIngestor.Settings(
                    List.of(q.erpCommandsDlq(), q.erpEventsDlq()), i.maxMessages(), i.leaseTtl(), i.callTimeout()));
        }

        @Bean(destroyMethod = "shutdownNow")
        ScheduledExecutorService dlqIngestorScheduler() {
            return Executors.newSingleThreadScheduledExecutor(Thread.ofVirtual().name("dlq-ingestor").factory());
        }

        @Bean
        SmartLifecycle dlqIngestorLifecycle(DlqIngestor ingestor, ScheduledExecutorService dlqIngestorScheduler,
                                            DlqProperties p, LoopHeartbeats heartbeats) {
            return new SmartLifecycle() {
                private volatile ScheduledFuture<?> loop;

                @Override
                public boolean isAutoStartup() {
                    return p.ingestor().autoStart();
                }

                @Override
                public void start() {
                    long ms = p.ingestor().interval().toMillis();
                    loop = dlqIngestorScheduler.scheduleWithFixedDelay(
                            heartbeats.beating("dlq-ingestor", ingestor::tick), ms, ms, TimeUnit.MILLISECONDS);
                }

                @Override
                public void stop() {
                    if (loop != null) {
                        loop.cancel(false);
                        loop = null;
                    }
                }

                @Override
                public boolean isRunning() {
                    return loop != null;
                }
            };
        }
    }
}
