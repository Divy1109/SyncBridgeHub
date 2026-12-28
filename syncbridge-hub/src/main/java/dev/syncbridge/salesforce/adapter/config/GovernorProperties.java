package dev.syncbridge.salesforce.adapter.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code syncbridge.governor.*} (docs/19 §4.2, ADR-0011). The share itself lives in ENT-09 (seeded 50% by V11,
 * changed at runtime by API-35), so that every process reads the same value.
 */
@ConfigurationProperties("syncbridge.governor")
public record GovernorProperties(
        @DefaultValue("20") int liveOnlyBelowPercent,
        @DefaultValue("5") int pauseBelowPercent,
        @DefaultValue("25") int resumeAbovePercent,
        @DefaultValue("15m") Duration limitPause,
        @DefaultValue("2s") Duration acquireWait,
        @DefaultValue Refresh refresh) {

    /** {@code governor-refresh}: {@code /limits} every {@code interval}; on in the {@code writer}/{@code all} roles. */
    public record Refresh(
            @DefaultValue("false") boolean enabled,
            @DefaultValue("true") boolean autoStart,
            @DefaultValue("60s") Duration interval,
            @DefaultValue("120s") Duration leaseTtl) {
    }
}
