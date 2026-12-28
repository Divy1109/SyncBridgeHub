package dev.syncbridge.sync.adapter.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * Inbox processor (WF-02, docs/19 §4.2). Runs where {@code enabled} is set (profiles {@code consumer} and {@code all});
 * {@code autoStart=false} lets tests start it. Retry settings of the same prefix are bound by the messaging module.
 */
@ConfigurationProperties("syncbridge.inbox")
public record InboxProcessorProperties(
        @DefaultValue("false") boolean enabled,
        @DefaultValue("true") boolean autoStart,
        @DefaultValue("4") int workers,
        @DefaultValue("20") int claimBatch,
        @DefaultValue("60s") Duration claimLease,
        @DefaultValue("250ms") Duration idlePoll) {
}
