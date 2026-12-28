package dev.syncbridge.erp.adapter.config;

import dev.syncbridge.erp.adapter.http.HttpErpClient;
import dev.syncbridge.erp.adapter.resilience.ErpResilience;
import dev.syncbridge.erp.adapter.sqs.ErpCommandPoller;
import dev.syncbridge.erp.adapter.sqs.ErpEventPoller;
import dev.syncbridge.erp.application.CommandEnvelopeParser;
import dev.syncbridge.erp.application.CommandOutcomeDispatcher;
import dev.syncbridge.erp.application.ErpCommandHandler;
import dev.syncbridge.erp.application.ErpEventIntake;
import dev.syncbridge.erp.application.OutcomeClassifier;
import dev.syncbridge.erp.port.CommandOutcomeListener;
import dev.syncbridge.erp.port.ErpClient;
import dev.syncbridge.messaging.api.DlqReplayTracker;
import dev.syncbridge.messaging.api.InboxWriter;
import dev.syncbridge.messaging.api.MessageFailureRecorder;
import dev.syncbridge.platform.api.AuditLog;
import dev.syncbridge.platform.api.FlowControl;
import dev.syncbridge.platform.api.InstanceId;
import dev.syncbridge.platform.api.LoopHeartbeats;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.services.sqs.SqsAsyncClient;
import tools.jackson.databind.json.JsonMapper;

/** Wiring of CMP-06 (T-3.5): HTTP client, command handling, and the QUE-01 poller in the consumer role. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({ErpProperties.class, ErpQueueProperties.class})
class ErpConfiguration {

    @Bean
    ErpResilience erpResilience(ErpProperties p, AuditLog audit, InstanceId instance, MeterRegistry meters) {
        ErpProperties.Resilience r = p.resilience();
        return new ErpResilience(new ErpResilience.Settings(p.bulkhead(), r.bulkheadMaxWait(), r.retryAttempts(),
                r.retryFirstWait(), r.retryMultiplier(), r.retryJitter(), r.windowSize(), r.minimumCalls(),
                r.failureRatePercent(), r.slowCall(), r.slowCallRatePercent(), r.openDuration(), r.halfOpenCalls()),
                audit, instance, meters);
    }

    @Bean
    @ConditionalOnMissingBean(ErpClient.class)
    ErpClient erpClient(ErpProperties p, ErpResilience resilience) {
        return resilience.decorate(new HttpErpClient(p.baseUrl(), p.apiKey(), p.connectTimeout(), p.readTimeout()));
    }

    /** ERPAPI-11 to ERPAPI-16 reads for reconciliation, through the same resilience stack. */
    @Bean
    dev.syncbridge.erp.api.ErpExports erpExports(ErpClient erp, JsonMapper json) {
        return new dev.syncbridge.erp.application.HttpErpExports(erp, json);
    }

    @Bean
    CommandEnvelopeParser commandEnvelopeParser(JsonMapper json) {
        return new CommandEnvelopeParser(json);
    }

    @Bean
    OutcomeClassifier outcomeClassifier(JsonMapper json) {
        return new OutcomeClassifier(json);
    }

    @Bean
    CommandOutcomeDispatcher commandOutcomeDispatcher(ObjectProvider<CommandOutcomeListener> listeners,
                                                      ObjectProvider<dev.syncbridge.erp.port.CommandOutcomeObserver>
                                                              observers,
                                                      DlqReplayTracker replays) {
        return new CommandOutcomeDispatcher(listeners.orderedStream().toList(), observers.orderedStream().toList(),
                replays);
    }

    @Bean
    ErpCommandHandler erpCommandHandler(CommandEnvelopeParser parser, ErpClient erp, OutcomeClassifier classifier,
                                        CommandOutcomeDispatcher dispatcher, MessageFailureRecorder failures,
                                        ErpProperties p, MeterRegistry meters) {
        return new ErpCommandHandler(parser, erp, classifier, dispatcher, failures, p.commands().retryDelays(),
                meters);
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(name = "syncbridge.erp.commands.enabled", havingValue = "true")
    static class CommandConsumerConfiguration {

        @Bean(destroyMethod = "shutdownNow")
        ScheduledExecutorService erpCommandScheduler(ErpProperties p) {
            return Executors.newScheduledThreadPool(p.commands().workers(),
                    Thread.ofVirtual().name("erp-commands-", 0).factory());
        }

        @Bean
        ErpCommandPoller erpCommandPoller(SqsAsyncClient sqs, ErpCommandHandler handler, FlowControl flows,
                                          ErpResilience resilience, ErpProperties p, ErpQueueProperties q,
                                          LoopHeartbeats heartbeats) {
            ErpProperties.Commands c = p.commands();
            return new ErpCommandPoller(sqs, handler, flows, resilience::allowsPolling,
                    new ErpCommandPoller.Settings(q.erpCommands(),
                    q.erpCommandsDlq(), c.workers(), c.maxMessages(), c.waitSeconds(), c.idlePoll(),
                    c.sqsCallTimeout()), heartbeats);
        }

        @Bean
        SmartLifecycle erpCommandLifecycle(ErpCommandPoller poller, ScheduledExecutorService erpCommandScheduler,
                                           ErpProperties p) {
            return new SmartLifecycle() {
                @Override
                public boolean isAutoStartup() {
                    return p.commands().autoStart();
                }

                @Override
                public void start() {
                    poller.start(erpCommandScheduler);
                }

                @Override
                public void stop() {
                    poller.stop();
                }

                @Override
                public boolean isRunning() {
                    return poller.isRunning();
                }
            };
        }
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(name = "syncbridge.erp.events.enabled", havingValue = "true")
    static class EventIntakeConfiguration {

        @Bean
        ErpEventIntake erpEventIntake(InboxWriter inbox, MessageFailureRecorder failures, JsonMapper json) {
            return new ErpEventIntake(inbox, failures, json);
        }

        @Bean
        ErpEventPoller erpEventPoller(SqsAsyncClient sqs, ErpEventIntake intake, FlowControl flows, ErpProperties p,
                                      ErpQueueProperties q) {
            ErpProperties.Events e = p.events();
            return new ErpEventPoller(sqs, intake, flows, new ErpEventPoller.Settings(q.erpEvents(), q.erpEventsDlq(),
                    e.maxMessages(), e.waitSeconds(), e.sqsCallTimeout(), e.retryDelays()));
        }

        @Bean(destroyMethod = "shutdownNow")
        ScheduledExecutorService erpEventScheduler() {
            return Executors.newSingleThreadScheduledExecutor(Thread.ofVirtual().name("erp-events").factory());
        }

        @Bean
        SmartLifecycle erpEventLifecycle(ErpEventPoller poller, ScheduledExecutorService erpEventScheduler,
                                         ErpProperties p, LoopHeartbeats heartbeats) {
            return new SmartLifecycle() {
                private volatile java.util.concurrent.ScheduledFuture<?> loop;

                @Override
                public boolean isAutoStartup() {
                    return p.events().autoStart();
                }

                @Override
                public void start() {
                    loop = erpEventScheduler.scheduleWithFixedDelay(heartbeats.beating("erp-events", () -> {
                        try {
                            while (loop != null && poller.pollOnce() > 0) {
                                heartbeats.beat("erp-events"); // keep receiving while there is work
                            }
                        } catch (RuntimeException ex) {
                            org.slf4j.LoggerFactory.getLogger(ErpEventPoller.class)
                                    .warn("ERP event poll failed: {}", ex.toString());
                        }
                    }), 0, p.events().idlePoll().toMillis(), java.util.concurrent.TimeUnit.MILLISECONDS);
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
