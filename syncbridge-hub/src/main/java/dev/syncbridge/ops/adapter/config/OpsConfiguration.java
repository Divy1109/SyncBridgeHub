package dev.syncbridge.ops.adapter.config;

import dev.syncbridge.platform.api.OpsCommands;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * ENT-19 housekeeping (docs/10 §8): idempotency keys past their 24 hours are deleted hourly by {@code syncbridge_app}.
 * Every process may run it; the delete is idempotent.
 */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "syncbridge.ops-api.purge-keys", havingValue = "true", matchIfMissing = true)
class OpsConfiguration {

    @Bean(destroyMethod = "shutdownNow")
    ScheduledExecutorService opsKeyPurgeExecutor() {
        return Executors.newSingleThreadScheduledExecutor(Thread.ofVirtual().name("ops-key-purge").factory());
    }

    @Bean
    SmartLifecycle opsKeyPurge(OpsCommands commands, ScheduledExecutorService opsKeyPurgeExecutor) {
        return new SmartLifecycle() {
            private volatile ScheduledFuture<?> task;

            @Override
            public void start() {
                task = opsKeyPurgeExecutor.scheduleWithFixedDelay(() -> {
                    try {
                        commands.purgeExpired();
                    } catch (RuntimeException e) { // a task that throws is never run again
                        LoggerFactory.getLogger(OpsConfiguration.class).warn("ops_command purge failed", e);
                    }
                }, 1, 60, TimeUnit.MINUTES);
            }

            @Override
            public void stop() {
                if (task != null) {
                    task.cancel(false);
                    task = null;
                }
            }

            @Override
            public boolean isRunning() {
                return task != null;
            }
        };
    }
}
