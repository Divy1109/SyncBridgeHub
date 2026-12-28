package dev.syncbridge.messaging.adapter.config;

import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** Inbox retry schedule (docs/13 §3.3): back-off per attempt, then {@code QUARANTINED} after {@code maxAttempts} (docs/19 §4.2). */
@ConfigurationProperties("syncbridge.inbox")
public record MessagingProperties(
        @DefaultValue({"10s", "1m", "5m", "30m", "2h"}) List<Duration> retryDelays,
        @DefaultValue("5") int maxAttempts) {
}
