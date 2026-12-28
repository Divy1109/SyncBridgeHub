package dev.syncbridge.platform.adapter.config;

import com.zaxxer.hikari.HikariDataSource;
import dev.syncbridge.platform.api.ClockPort;
import dev.syncbridge.platform.api.LeaseService;
import dev.syncbridge.platform.api.RetentionDataSource;
import dev.syncbridge.platform.api.RetentionTarget;
import dev.syncbridge.platform.application.RetentionJob;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.LockSupport;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.support.CronExpression;

/**
 * WF-17 wiring: the retention role's connection pool (opened on first use), the job, and in the {@code reconciler}
 * role its schedule.
 */
@Configuration(proxyBeanMethods = false)
class RetentionConfiguration {

    @Bean
    RetentionDataSource retentionDataSource(RetentionProperties p, @Value("${spring.datasource.url}") String appUrl) {
        HikariDataSource ds = new HikariDataSource(); // no connection until the first purge
        RetentionProperties.Datasource d = p.datasource();
        ds.setJdbcUrl(d.url() == null || d.url().isBlank() ? appUrl : d.url());
        ds.setUsername(d.username());
        ds.setPassword(d.password());
        ds.setMaximumPoolSize(d.maximumPoolSize());
        ds.setPoolName("retention");
        return new RetentionDataSource(ds);
    }

    @Bean
    RetentionJob retentionJob(List<RetentionTarget> targets, LeaseService leases, ClockPort clock, MeterRegistry meters,
                              RetentionProperties p) {
        return new RetentionJob(targets, leases, clock, meters, CronExpression.parse(p.schedule()),
                new RetentionJob.Settings(p.batchSize(), p.pause(), p.timeLimit(), p.leaseTtl()),
                d -> LockSupport.parkNanos(d.toNanos()));
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(name = "syncbridge.retention.enabled", havingValue = "true")
    static class SchedulerConfiguration {

        @Bean(destroyMethod = "shutdownNow")
        ScheduledExecutorService retentionExecutor() {
            return Executors.newSingleThreadScheduledExecutor(Thread.ofVirtual().name("retention").factory());
        }

        @Bean
        SmartLifecycle retentionLifecycle(RetentionJob job, ScheduledExecutorService retentionExecutor,
                                          RetentionProperties p) {
            return new SmartLifecycle() {
                private volatile ScheduledFuture<?> ticks;

                @Override
                public boolean isAutoStartup() {
                    return p.autoStart();
                }

                @Override
                public void start() {
                    ticks = retentionExecutor.scheduleWithFixedDelay(() -> {
                        try {
                            job.tick();
                        } catch (RuntimeException e) { // a task that throws is never run again
                            LoggerFactory.getLogger(RetentionConfiguration.class).error("retention loop failed", e);
                        }
                    }, p.tick().toMillis(), p.tick().toMillis(), TimeUnit.MILLISECONDS);
                }

                @Override
                public void stop() {
                    if (ticks != null) {
                        ticks.cancel(false);
                        ticks = null;
                    }
                }

                @Override
                public boolean isRunning() {
                    return ticks != null;
                }
            };
        }
    }
}
