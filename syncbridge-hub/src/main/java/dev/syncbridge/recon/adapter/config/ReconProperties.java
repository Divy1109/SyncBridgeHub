package dev.syncbridge.recon.adapter.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code syncbridge.recon.*} (docs/19 §6, WF-11). {@code enabled} is set by the {@code reconciler}/{@code all} role
 * profiles and starts the scheduler and the verifier; {@code schedule} is a cron expression in UTC; {@code autoStart=false} lets tests drive them.
 * {@code corporateCurrency} is the org currency of a single-currency org (snapshots of missed orders).
 */
@ConfigurationProperties("syncbridge.recon")
public record ReconProperties(
        @DefaultValue("false") boolean enabled,
        @DefaultValue("true") boolean autoStart,
        @DefaultValue("0 0 21 * * *") String schedule,
        @DefaultValue("1m") Duration tick,
        @DefaultValue("10s") Duration verifyInterval,
        @DefaultValue("2m") Duration leaseTtl,
        @DefaultValue("200") int pageSize,
        @DefaultValue("3") int pageAttempts,
        @DefaultValue("15m") Duration settle,
        @DefaultValue("1h") Duration overlap,
        @DefaultValue("7d") Duration fullEvery,
        @DefaultValue("60m") Duration timeLimit,
        @DefaultValue("15m") Duration stuckPending,
        @DefaultValue("30m") Duration repairTimeout,
        @DefaultValue("20") int verifyBatch,
        @DefaultValue("INR") String corporateCurrency) {
}
