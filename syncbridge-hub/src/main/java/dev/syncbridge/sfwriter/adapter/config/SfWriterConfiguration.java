package dev.syncbridge.sfwriter.adapter.config;

import dev.syncbridge.platform.api.FlowControl;
import dev.syncbridge.platform.api.InstanceId;
import dev.syncbridge.platform.api.LoopHeartbeats;
import dev.syncbridge.sfwriter.api.SfWriteQueue;
import dev.syncbridge.sfwriter.application.DefaultSfWriteQueue;
import dev.syncbridge.sfwriter.application.SfWriteBatches;
import dev.syncbridge.sfwriter.application.SfWriter;
import dev.syncbridge.sfwriter.application.WriterSettings;
import dev.syncbridge.sfwriter.port.SalesforceWriteGateway;
import dev.syncbridge.sfwriter.port.SfWriteOutcomeListener;
import dev.syncbridge.sfwriter.port.SfWriteRepository;
import dev.syncbridge.sfwriter.port.SfWrittenValuesListener;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.SmartLifecycle;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** Wiring of CMP-07 (T-3.7). */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(WriterProperties.class)
class SfWriterConfiguration {

    static WriterSettings settings(WriterProperties p) {
        return new WriterSettings(p.batchMax(), p.lease(), p.poll(), p.retryInitial(), p.retryMax(), p.maxAttempts());
    }

    @Bean
    SfWriteQueue sfWriteQueue(SfWriteRepository writes) {
        return new DefaultSfWriteQueue(writes);
    }

    @Bean
    SfWriteBatches sfWriteBatches(SfWriteRepository writes, ObjectProvider<SfWriteOutcomeListener> listeners,
                                  ObjectProvider<SfWrittenValuesListener> observers, WriterProperties p) {
        return new SfWriteBatches(writes, listeners.orderedStream().toList(), observers.orderedStream().toList(),
                settings(p));
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(name = "syncbridge.writer.enabled", havingValue = "true")
    static class WriterLoopConfiguration {

        @Bean(destroyMethod = "shutdownNow")
        ScheduledExecutorService sfWriterScheduler() {
            return Executors.newSingleThreadScheduledExecutor(Thread.ofVirtual().name("sf-writer").factory());
        }

        @Bean
        SfWriter sfWriter(SfWriteBatches batches, SalesforceWriteGateway salesforce, FlowControl flows,
                          WriterProperties p, InstanceId instance, MeterRegistry meters,
                          LoopHeartbeats heartbeats) {
            return new SfWriter(batches, salesforce, flows, settings(p), instance.value() + "#writer", meters,
                    heartbeats);
        }

        @Bean
        SmartLifecycle sfWriterLifecycle(SfWriter writer, ScheduledExecutorService sfWriterScheduler,
                                         WriterProperties p) {
            return new SmartLifecycle() {
                @Override
                public boolean isAutoStartup() {
                    return p.autoStart();
                }

                @Override
                public void start() {
                    writer.start(sfWriterScheduler);
                }

                @Override
                public void stop() {
                    writer.stop();
                }

                @Override
                public boolean isRunning() {
                    return writer.isRunning();
                }
            };
        }
    }
}
