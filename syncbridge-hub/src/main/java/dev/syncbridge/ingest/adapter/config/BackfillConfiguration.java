package dev.syncbridge.ingest.adapter.config;

import dev.syncbridge.ingest.application.BackfillRuns;
import dev.syncbridge.ingest.application.BackfillSettings;
import dev.syncbridge.ingest.application.BackfillWorker;
import dev.syncbridge.ingest.application.GapFetcher;
import dev.syncbridge.ingest.application.SnapshotQueries;
import dev.syncbridge.ingest.port.BackfillRunRepository;
import dev.syncbridge.ingest.port.SalesforceQueries;
import dev.syncbridge.messaging.api.InboxFetchQueue;
import dev.syncbridge.messaging.api.InboxWriter;
import dev.syncbridge.platform.api.ClockPort;
import dev.syncbridge.platform.api.FlowControl;
import dev.syncbridge.platform.api.IdGenerator;
import dev.syncbridge.platform.api.InstanceId;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import tools.jackson.databind.json.JsonMapper;

/**
 * WF-09 wiring. Opening runs ({@link BackfillRuns}) is available in every role (the listener opens them on an
 * invalid replay ID); the worker and the gap fetcher run in the {@code reconciler} role.
 */
@Configuration(proxyBeanMethods = false)
class BackfillConfiguration {

    @Bean
    BackfillSettings backfillSettings(BackfillProperties p) {
        return new BackfillSettings(p.bulkThreshold(), p.pageSize(), p.pageAttempts(), p.bulkPoll(), p.bulkMaxWait(),
                p.lease(), p.lookBack(), p.initialWindow(), p.fetchBatch());
    }

    @Bean
    SnapshotQueries snapshotQueries(JsonMapper json) {
        return new SnapshotQueries(json);
    }

    @Bean
    BackfillRuns backfillRuns(BackfillRunRepository runs, InboxWriter inbox, InboxFetchQueue fetches,
                              IdGenerator ids, BackfillSettings settings, MeterRegistry meters) {
        return new BackfillRuns(runs, inbox, fetches, ids, settings, meters);
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(name = "syncbridge.backfill.enabled", havingValue = "true")
    static class WorkerConfiguration {

        @Bean
        BackfillWorker backfillWorker(BackfillRuns runs, SalesforceQueries salesforce, SnapshotQueries snapshots,
                                      FlowControl flows, ClockPort clock, BackfillSettings settings,
                                      InstanceId instance,
                                      org.springframework.context.ApplicationEventPublisher events) {
            return new BackfillWorker(runs, salesforce, snapshots, flows, clock, settings,
                    instance.value() + ":backfill", d -> LockSupport.parkNanos(d.toNanos()), events::publishEvent);
        }

        @Bean
        GapFetcher gapFetcher(InboxFetchQueue queue, BackfillRuns runs, SalesforceQueries salesforce,
                              SnapshotQueries snapshots, FlowControl flows, ClockPort clock,
                              BackfillSettings settings, InstanceId instance) {
            return new GapFetcher(queue, runs, salesforce, snapshots, flows, clock, settings,
                    instance.value() + ":gap-fetch");
        }

        @Bean(destroyMethod = "shutdownNow")
        ScheduledExecutorService backfillScheduler() {
            return Executors.newScheduledThreadPool(2, Thread.ofVirtual().name("backfill-", 0).factory());
        }

        @Bean
        SmartLifecycle backfillLifecycle(BackfillWorker worker, GapFetcher gaps,
                                         ScheduledExecutorService backfillScheduler, BackfillProperties p) {
            return new SmartLifecycle() {
                private volatile ScheduledFuture<?> runs;
                private volatile ScheduledFuture<?> fetches;

                @Override
                public boolean isAutoStartup() {
                    return p.autoStart();
                }

                @Override
                public void start() {
                    long ms = p.interval().toMillis();
                    runs = backfillScheduler.scheduleWithFixedDelay(() -> safely(() -> {
                        worker.runOnce();
                    }), ms, ms,
                            TimeUnit.MILLISECONDS);
                    fetches = backfillScheduler.scheduleWithFixedDelay(() -> safely(() -> {
                        gaps.pollOnce();
                    }), ms, ms,
                            TimeUnit.MILLISECONDS);
                }

                @Override
                public void stop() {
                    if (runs != null) {
                        runs.cancel(false);
                        fetches.cancel(false);
                        runs = null;
                    }
                }

                @Override
                public boolean isRunning() {
                    return runs != null;
                }
            };
        }

        /** A scheduled task that throws is never run again; log and keep the loop alive. */
        private static void safely(Runnable task) {
            try {
                task.run();
            } catch (RuntimeException e) {
                org.slf4j.LoggerFactory.getLogger(BackfillConfiguration.class).error("backfill loop failed", e);
            }
        }
    }
}
