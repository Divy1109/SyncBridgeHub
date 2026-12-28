package dev.syncbridge.ingest.adapter.config;

import dev.syncbridge.ingest.port.StartPosition;
import java.time.Duration;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code syncbridge.listener.*} (docs/19 §4.2). {@code enabled} is set by the {@code listener}/{@code all} role
 * profiles; {@code seed} fixes the back-off jitter and {@code autoStart=false} lets tests start the role themselves.
 */
@ConfigurationProperties("syncbridge.listener")
public record ListenerProperties(
        @DefaultValue("false") boolean enabled,
        @DefaultValue("true") boolean autoStart,
        @DefaultValue({"/event/SB_Order_Submitted__e", "/data/AccountChangeEvent", "/data/OpportunityChangeEvent"})
        List<String> channels,
        @DefaultValue("100") int batchSize,
        @DefaultValue("30") int leaseSeconds,
        @DefaultValue("10s") Duration renewInterval,
        @DefaultValue("LATEST") StartPosition.Kind firstStart,
        @DefaultValue("1s") Duration backoffInitial,
        @DefaultValue("60s") Duration backoffMax,
        @DefaultValue({"1s", "2s", "4s"}) List<Duration> dbRetryDelays,
        @DefaultValue("10") int reconnectAlarmAfter,
        @Nullable Long seed) {
}
