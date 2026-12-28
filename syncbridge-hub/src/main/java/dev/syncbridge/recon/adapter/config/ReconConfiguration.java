package dev.syncbridge.recon.adapter.config;

import dev.syncbridge.erp.api.ErpExports;
import dev.syncbridge.messaging.api.InboxActivity;
import dev.syncbridge.messaging.api.InboxWriter;
import dev.syncbridge.platform.api.BackfillCompleted;
import dev.syncbridge.platform.api.ClockPort;
import dev.syncbridge.platform.api.FlowControl;
import dev.syncbridge.platform.api.IdGenerator;
import dev.syncbridge.platform.api.LeaseService;
import dev.syncbridge.recon.application.ReconComponents;
import dev.syncbridge.recon.application.ReconRuns;
import dev.syncbridge.recon.application.ReconScheduler;
import dev.syncbridge.recon.application.ReconSettings;
import dev.syncbridge.recon.application.ReconWriteOutcomes;
import dev.syncbridge.recon.application.ReconciliationRunner;
import dev.syncbridge.recon.application.RepairService;
import dev.syncbridge.recon.application.RepairVerifier;
import dev.syncbridge.recon.port.ReconRepository;
import dev.syncbridge.recon.port.SalesforceRecords;
import dev.syncbridge.sfwriter.api.SfWriteQueue;
import dev.syncbridge.sync.api.ReconSupport;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.event.EventListener;
import tools.jackson.databind.json.JsonMapper;

/**
 * WF-11 wiring. The engine (runner, repairs, verifier) and the writer's outcome listener exist in every role (the
 * writer reports repair writes, and the operator API starts runs); the scheduler and the verifier loop run in the
 * {@code reconciler} role. Salesforce and ERP clients are looked up when a run starts.
 */
@Configuration(proxyBeanMethods = false)
class ReconConfiguration {

    @Bean
    ReconSettings reconSettings(ReconProperties p) {
        return new ReconSettings(p.pageSize(), p.pageAttempts(), p.settle(), p.overlap(), p.fullEvery(),
                p.timeLimit(), p.stuckPending(), p.repairTimeout(), p.verifyBatch(), p.corporateCurrency());
    }

    @Bean
    ReconRuns reconRuns(ReconRepository repo, SfWriteQueue writes, InboxWriter inbox, ReconSupport sync) {
        return new ReconRuns(repo, writes, inbox, sync);
    }

    @Bean
    ReconComponents reconComponents(ReconRepository repo, ReconRuns runs, ObjectProvider<SalesforceRecords> salesforce,
                                    ObjectProvider<ErpExports> erp, ReconSupport sync, InboxActivity inbox,
                                    SfWriteQueue writes, FlowControl flows, ClockPort clock, IdGenerator ids,
                                    ReconSettings settings, JsonMapper json, MeterRegistry meters) {
        return new ReconComponents(repo, runs, salesforce::getObject, erp::getObject, sync, inbox, writes, flows,
                clock, ids, settings, json, meters);
    }

    @Bean
    ReconciliationRunner reconciliationRunner(ReconComponents c) {
        return c.runner();
    }

    @Bean
    RepairService repairService(ReconComponents c) {
        return c.repairs();
    }

    @Bean
    RepairVerifier repairVerifier(ReconComponents c) {
        return c.verifier();
    }

    /** Owns the thread operator runs execute on (an {@code ExecutorService} bean would replace Boot's default). */
    @Bean(destroyMethod = "close")
    dev.syncbridge.recon.application.ReconActionService reconActions(ReconciliationRunner runner,
                                                                     RepairService repairs, ReconRepository repo,
                                                                     dev.syncbridge.platform.api.AuditLog audit) {
        return new dev.syncbridge.recon.application.ReconActionService(runner, repairs, repo, audit,
                java.util.concurrent.Executors.newSingleThreadExecutor(
                        Thread.ofVirtual().name("recon-request").factory()));
    }

    @Bean
    ReconWriteOutcomes reconWriteOutcomes(ReconRepository repo) {
        return new ReconWriteOutcomes(repo);
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(name = "syncbridge.recon.enabled", havingValue = "true")
    static class SchedulerConfiguration {

        @Bean
        ReconScheduler reconScheduler(ReconciliationRunner runner, ReconRepository repo, LeaseService leases,
                                      ClockPort clock, ReconProperties p) {
            return new ReconScheduler(runner, repo, leases, clock,
                    org.springframework.scheduling.support.CronExpression.parse(p.schedule()), p.leaseTtl());
        }

        @Bean
        BackfillTrigger reconBackfillTrigger(ReconScheduler scheduler) {
            return new BackfillTrigger(scheduler);
        }

        @Bean(destroyMethod = "shutdownNow")
        ScheduledExecutorService reconExecutor() {
            return Executors.newScheduledThreadPool(2, Thread.ofVirtual().name("recon-", 0).factory());
        }

        @Bean
        SmartLifecycle reconLifecycle(ReconScheduler scheduler, RepairVerifier verifier,
                                      ScheduledExecutorService reconExecutor, ReconProperties p, LeaseService leases) {
            return new SmartLifecycle() {
                private volatile ScheduledFuture<?> ticks;
                private volatile ScheduledFuture<?> verifies;

                @Override
                public boolean isAutoStartup() {
                    return p.autoStart();
                }

                @Override
                public void start() {
                    ticks = reconExecutor.scheduleWithFixedDelay(() -> safely(scheduler::tick),
                            p.tick().toMillis(), p.tick().toMillis(), TimeUnit.MILLISECONDS);
                    verifies = reconExecutor.scheduleWithFixedDelay(() -> safely(() -> {
                        if (leases.current(ReconScheduler.LEASE).isPresent()) {
                            verifier.pollOnce();
                        }
                    }), p.verifyInterval().toMillis(), p.verifyInterval().toMillis(), TimeUnit.MILLISECONDS);
                }

                @Override
                public void stop() {
                    if (ticks != null) {
                        ticks.cancel(false);
                        verifies.cancel(false);
                        ticks = null;
                    }
                }

                @Override
                public boolean isRunning() {
                    return ticks != null;
                }
            };
        }

        /** A completed backfill asks for a POST_BACKFILL run of its entity (WF-11 trigger). */
        static final class BackfillTrigger {

            private final ReconScheduler scheduler;

            BackfillTrigger(ReconScheduler scheduler) {
                this.scheduler = scheduler;
            }

            @EventListener
            public void on(BackfillCompleted e) {
                scheduler.afterBackfill(e.entity());
            }
        }

        /** A scheduled task that throws is never run again; log and keep the loop alive. */
        private static void safely(Runnable task) {
            try {
                task.run();
            } catch (RuntimeException e) {
                LoggerFactory.getLogger(ReconConfiguration.class).error("reconciliation loop failed", e);
            }
        }
    }
}
