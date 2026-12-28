package dev.syncbridge.platform.adapter.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code syncbridge.retention.*} (docs/19 §4.2, WF-17). {@code enabled} is set by the {@code reconciler}/{@code all}
 * role profiles and starts the daily schedule (a cron expression in UTC); {@code autoStart=false} lets tests drive it.
 * The data source connects as {@code syncbridge_retention}.
 */
@ConfigurationProperties("syncbridge.retention")
public record RetentionProperties(
        @DefaultValue("false") boolean enabled,
        @DefaultValue("true") boolean autoStart,
        @DefaultValue("0 0 23 * * *") String schedule,
        @DefaultValue("1m") Duration tick,
        @DefaultValue("2m") Duration leaseTtl,
        @DefaultValue("5000") int batchSize,
        @DefaultValue("200ms") Duration pause,
        @DefaultValue("15m") Duration timeLimit,
        @DefaultValue Datasource datasource) {

    /** Connection settings of the retention role; the URL defaults to the application's. */
    public record Datasource(String url, @DefaultValue("syncbridge_retention") String username, String password,
                             @DefaultValue("2") int maximumPoolSize) {
    }
}
