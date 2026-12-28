package dev.syncbridge.mockerp.events;

import dev.syncbridge.mockerp.MockErpProperties;
import dev.syncbridge.mockerp.persistence.ErpOutboxRepository;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import software.amazon.awssdk.services.sqs.SqsAsyncClient;

/** Starts the ERP event publisher when {@code mockerp.events.publish-enabled} is true. */
@Configuration(proxyBeanMethods = false)
@ConditionalOnProperty(name = "mockerp.events.publish-enabled", havingValue = "true")
class EventPublishingConfiguration {

    @Bean
    ErpEventPublisher erpEventPublisher(ErpOutboxRepository outbox, SqsAsyncClient sqs, MockErpProperties p) {
        return new ErpEventPublisher(outbox, sqs, p.events().queue());
    }

    @Bean
    SmartLifecycle erpEventPublishing(ErpEventPublisher publisher, MockErpProperties p) {
        return new SmartLifecycle() {
            private ScheduledExecutorService scheduler;

            @Override
            public void start() {
                scheduler = Executors.newSingleThreadScheduledExecutor(Thread.ofVirtual().name("erp-events").factory());
                scheduler.scheduleWithFixedDelay(() -> {
                    try {
                        while (publisher.publishOnce() > 0) {
                            // drain while there is work
                        }
                    } catch (RuntimeException e) {
                        org.slf4j.LoggerFactory.getLogger(ErpEventPublisher.class).warn("publish loop: {}", e.toString());
                    }
                }, 0, p.events().pollMs(), TimeUnit.MILLISECONDS);
            }

            @Override
            public void stop() {
                if (scheduler != null) {
                    scheduler.shutdownNow();
                }
            }

            @Override
            public boolean isRunning() {
                return scheduler != null && !scheduler.isShutdown();
            }
        };
    }
}
