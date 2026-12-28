package dev.syncbridge.saga.adapter.config;

import dev.syncbridge.platform.api.LoopHeartbeats;
import dev.syncbridge.saga.application.SagaSettings;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import dev.syncbridge.platform.api.FlowControl;
import dev.syncbridge.platform.api.LeaseService;
import dev.syncbridge.saga.application.SagaOperations;
import dev.syncbridge.saga.application.SagaSweeper;
import dev.syncbridge.saga.port.SagaRepository;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(SagaProperties.class)
public class SagaConfiguration {

    @Bean
    SagaSettings sagaSettings(SagaProperties p) {
        return new SagaSettings(p.stepDeadline());
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(name = "syncbridge.saga.sweeper.enabled", havingValue = "true")
    static class SweeperConfiguration {

        @Bean
        SagaSweeper sagaSweeper(SagaRepository sagas, SagaOperations operations, FlowControl flows,
                                LeaseService leases, MeterRegistry meters, SagaProperties p) {
            return new SagaSweeper(sagas, operations, flows, leases, meters,
                    new SagaSweeper.Settings(p.sweeper().batch(), p.sweeper().leaseTtl()));
        }

        @Bean(destroyMethod = "shutdownNow")
        ScheduledExecutorService sagaSweeperScheduler() {
            return Executors.newSingleThreadScheduledExecutor(Thread.ofVirtual().name("saga-sweeper").factory());
        }

        @Bean
        SmartLifecycle sagaSweeperLifecycle(SagaSweeper sweeper, ScheduledExecutorService sagaSweeperScheduler,
                                            SagaProperties p, LoopHeartbeats heartbeats) {
            return new SmartLifecycle() {
                private volatile ScheduledFuture<?> loop;

                @Override
                public boolean isAutoStartup() {
                    return p.sweeper().autoStart();
                }

                @Override
                public void start() {
                    long ms = p.sweeper().interval().toMillis();
                    loop = sagaSweeperScheduler.scheduleWithFixedDelay(
                            heartbeats.beating("saga-sweeper", sweeper::tick), ms, ms, TimeUnit.MILLISECONDS);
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
