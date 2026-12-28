package dev.syncbridge.sync.adapter.config;

import dev.syncbridge.messaging.api.InboxClaimer;
import dev.syncbridge.platform.api.FlowControl;
import dev.syncbridge.platform.api.InstanceId;
import dev.syncbridge.platform.api.LoopHeartbeats;
import dev.syncbridge.sync.application.EchoPolicy;
import dev.syncbridge.sync.application.InboxApplyService;
import dev.syncbridge.sync.application.InboxProcessor;
import dev.syncbridge.sync.application.InboxProcessorSettings;
import dev.syncbridge.sync.application.ValidationChain;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({SyncProperties.class, InboxProcessorProperties.class})
class SyncConfiguration {

    @Bean
    EchoPolicy echoPolicy(SyncProperties p) {
        return new EchoPolicy(p.integrationUserId());
    }

    /** Stores written group hashes after Salesforce writes (docs/12 §2.5 step 2). */
    @Bean
    dev.syncbridge.sync.application.WrittenValuesRecorder writtenValuesRecorder(
            dev.syncbridge.sync.port.SyncRecordRepository records, dev.syncbridge.platform.api.ClockPort clock) {
        return new dev.syncbridge.sync.application.WrittenValuesRecorder(records, clock);
    }

    /** ENT-06 policies cached 30 s on the clock port (ADR-0012; FR-12 AC2 allows 60 s). */
    @Bean
    dev.syncbridge.sync.application.FieldPolicyService fieldPolicyService(
            dev.syncbridge.sync.port.FieldPolicyRepository policies, dev.syncbridge.platform.api.AuditLog audit,
            dev.syncbridge.platform.api.ClockPort clock) {
        return new dev.syncbridge.sync.application.FieldPolicyService(policies, audit, clock,
                dev.syncbridge.sync.application.FieldPolicyService.CACHE_TTL);
    }

    /** WF-10 conflict cases inside TX-03. */
    @Bean
    dev.syncbridge.sync.application.FieldConflicts fieldConflicts(dev.syncbridge.sync.port.ConflictCaseRepository cases,
                                                                  dev.syncbridge.platform.api.IdGenerator ids,
                                                                  dev.syncbridge.platform.api.ClockPort clock,
                                                                  MeterRegistry meters) {
        return new dev.syncbridge.sync.application.FieldConflicts(cases, ids, clock, meters);
    }

    @Bean
    dev.syncbridge.sync.application.MasterDataSettings masterDataSettings(SyncProperties p) {
        return new dev.syncbridge.sync.application.MasterDataSettings(p.standardPricebookId(), p.multiCurrency());
    }

    /** The shipping address both ways through the resolver (T-5.2). */
    @Bean
    dev.syncbridge.sync.application.AddressSync addressSync(dev.syncbridge.sync.application.FieldPolicyService policies,
                                                            dev.syncbridge.sync.application.FieldConflicts conflicts,
                                                            dev.syncbridge.messaging.api.OutboxAppender outbox,
                                                            dev.syncbridge.sfwriter.api.SfWriteQueue writes,
                                                            tools.jackson.databind.json.JsonMapper json,
                                                            dev.syncbridge.platform.api.ClockPort clock) {
        return new dev.syncbridge.sync.application.AddressSync(policies, conflicts, outbox, writes, json, clock);
    }

    /** MSG-07 outcomes (owner) and {@code EnsureCustomer} outcomes (observer: links the Account). */
    @Bean
    dev.syncbridge.sync.application.CustomerCommandOutcomes customerCommandOutcomes(
            dev.syncbridge.sync.port.SyncRecordRepository records, dev.syncbridge.sync.application.AddressSync address,
            dev.syncbridge.platform.api.IdGenerator ids) {
        return new dev.syncbridge.sync.application.CustomerCommandOutcomes(records, address, ids);
    }

    /** What reconciliation reads and opens through the sync module (CMP-08, T-5.6). */
    @Bean
    dev.syncbridge.sync.api.ReconSupport reconSupport(dev.syncbridge.sync.port.SyncRecordRepository records,
            dev.syncbridge.sync.port.ConflictCaseRepository cases,
            dev.syncbridge.sync.application.FieldPolicyService policies, dev.syncbridge.saga.api.OrderSagas sagas,
            dev.syncbridge.sync.application.MasterDataSettings settings, dev.syncbridge.platform.api.IdGenerator ids,
            dev.syncbridge.sync.application.FieldConflicts conflicts) {
        return new dev.syncbridge.sync.application.ReconSupportService(records, cases, policies, sagas, settings, ids,
                conflicts);
    }

    /** API-23 semantics: an operator decides a field conflict. */
    @Bean
    dev.syncbridge.sync.application.ConflictResolutionService conflictResolutionService(
            dev.syncbridge.sync.port.ConflictCaseRepository cases, dev.syncbridge.sync.port.SyncRecordRepository records,
            dev.syncbridge.sync.application.AddressSync address,
            dev.syncbridge.sync.application.FieldConflicts conflicts, dev.syncbridge.platform.api.AuditLog audit,
            dev.syncbridge.platform.api.ClockPort clock) {
        return new dev.syncbridge.sync.application.ConflictResolutionService(cases, records, address, conflicts, audit,
                clock);
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(name = "syncbridge.inbox.enabled", havingValue = "true")
    static class ProcessorConfiguration {

        @Bean(destroyMethod = "shutdownNow")
        ScheduledExecutorService inboxWorkers(InboxProcessorProperties p) {
            return Executors.newScheduledThreadPool(p.workers(), Thread.ofVirtual().name("inbox-", 0).factory());
        }

        @Bean
        InboxProcessor inboxProcessor(InboxClaimer claimer, ValidationChain chain, InboxApplyService apply,
                                      FlowControl flows, InstanceId instance, InboxProcessorProperties p,
                                      ScheduledExecutorService inboxWorkers, MeterRegistry meters,
                                      LoopHeartbeats heartbeats) {
            return new InboxProcessor(claimer, chain, apply, flows, instance,
                    new InboxProcessorSettings(p.workers(), p.claimBatch(), p.claimLease(), p.idlePoll(), false),
                    inboxWorkers, meters, heartbeats);
        }

        @Bean
        SmartLifecycle inboxProcessorLifecycle(InboxProcessor processor, InboxProcessorProperties p) {
            return new SmartLifecycle() {
                private volatile boolean running;

                @Override
                public boolean isAutoStartup() {
                    return p.autoStart();
                }

                @Override
                public void start() {
                    processor.start();
                    running = true;
                }

                @Override
                public void stop() {
                    processor.stop();
                    running = false;
                }

                @Override
                public boolean isRunning() {
                    return running;
                }
            };
        }
    }
}
