package dev.syncbridge.ingest.adapter.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code syncbridge.backfill.*} (docs/19 §6, WF-09). {@code enabled} is set by the {@code reconciler}/{@code all}
 * role profiles and starts the backfill worker and the gap fetcher; {@code autoStart=false} lets tests drive them.
 */
@ConfigurationProperties("syncbridge.backfill")
public record BackfillProperties(
        @DefaultValue("false") boolean enabled,
        @DefaultValue("true") boolean autoStart,
        @DefaultValue("2000") int bulkThreshold,
        @DefaultValue("2000") int pageSize,
        @DefaultValue("3") int pageAttempts,
        @DefaultValue("10s") Duration bulkPoll,
        @DefaultValue("30m") Duration bulkMaxWait,
        @DefaultValue("5m") Duration lease,
        @DefaultValue("5m") Duration lookBack,
        @DefaultValue("72h") Duration initialWindow,
        @DefaultValue("10") int fetchBatch,
        @DefaultValue("5s") Duration interval) {
}
