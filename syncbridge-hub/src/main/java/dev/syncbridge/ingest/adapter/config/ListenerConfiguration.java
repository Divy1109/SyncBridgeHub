package dev.syncbridge.ingest.adapter.config;

import dev.syncbridge.ingest.application.ListenerBatchService;
import dev.syncbridge.ingest.application.ListenerSettings;
import dev.syncbridge.ingest.application.ListenerSupervisor;
import dev.syncbridge.ingest.port.ChangeStreamPort;
import dev.syncbridge.ingest.port.CheckpointRepository;
import dev.syncbridge.platform.api.InstanceId;
import dev.syncbridge.platform.api.LeaseService;
import dev.syncbridge.platform.api.LoopHeartbeats;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.Random;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Starts the listener role when {@code syncbridge.listener.enabled=true}. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "syncbridge.listener.enabled", havingValue = "true")
class ListenerConfiguration {

    @Bean(destroyMethod = "shutdownNow")
    ScheduledExecutorService listenerScheduler() {
        return Executors.newScheduledThreadPool(2, Thread.ofVirtual().name("listener-", 0).factory());
    }

    @Bean
    ListenerSupervisor listenerSupervisor(LeaseService leases, ChangeStreamPort streams, ListenerBatchService batches,
                                          CheckpointRepository checkpoints, InstanceId instance,
                                          ListenerProperties p, ScheduledExecutorService listenerScheduler,
                                          MeterRegistry meters, LoopHeartbeats heartbeats) {
        return new ListenerSupervisor(leases, streams, batches, checkpoints, instance, settings(p), listenerScheduler,
                meters, p.seed() == null ? new Random() : new Random(p.seed()), ListenerConfiguration::pause,
                heartbeats);
    }

    @Bean
    SmartLifecycle listenerLifecycle(ListenerSupervisor supervisor, ListenerProperties p) {
        return new SmartLifecycle() {
            private volatile boolean running;

            @Override
            public boolean isAutoStartup() {
                return p.autoStart();
            }

            @Override
            public void start() {
                supervisor.start();
                running = true;
            }

            @Override
            public void stop() {
                supervisor.shutdown();
                running = false;
            }

            @Override
            public boolean isRunning() {
                return running;
            }
        };
    }

    static ListenerSettings settings(ListenerProperties p) {
        return new ListenerSettings(p.channels(), p.batchSize(), Duration.ofSeconds(p.leaseSeconds()),
                p.renewInterval(), p.firstStart(), p.backoffInitial(), p.backoffMax(), p.dbRetryDelays(),
                p.reconnectAlarmAfter());
    }

    private static void pause(Duration d) {
        try {
            Thread.sleep(d);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}
