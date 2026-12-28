package dev.syncbridge.messaging.adapter.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** WF-05 relay (docs/19 §4.2); runs where {@code enabled} is set (profiles {@code relay} and {@code all}). */
@ConfigurationProperties("syncbridge.relay")
public record RelayProperties(
        @DefaultValue("false") boolean enabled,
        @DefaultValue("true") boolean autoStart,
        @DefaultValue("250") long pollMillis,
        @DefaultValue("2000") long idleMaxMillis,
        @DefaultValue("10") int batchSize,
        @DefaultValue("30s") Duration lease,
        @DefaultValue("1s") Duration retryInitial,
        @DefaultValue("5m") Duration retryMax,
        @DefaultValue("5s") Duration sendTimeout) {
}
