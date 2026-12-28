package dev.syncbridge.sfwriter.adapter.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** {@code syncbridge.writer.*} (docs/19 §4.2); the loop runs in the {@code writer} and {@code all} profiles. */
@ConfigurationProperties("syncbridge.writer")
public record WriterProperties(
        @DefaultValue("false") boolean enabled,
        @DefaultValue("true") boolean autoStart,
        @DefaultValue("200") int batchMax,
        @DefaultValue("500ms") Duration poll,
        @DefaultValue("60s") Duration lease,
        @DefaultValue("5s") Duration retryInitial,
        @DefaultValue("5m") Duration retryMax,
        @DefaultValue("8") int maxAttempts) {
}
