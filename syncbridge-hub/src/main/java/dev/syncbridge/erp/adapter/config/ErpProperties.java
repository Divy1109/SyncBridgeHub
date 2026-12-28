package dev.syncbridge.erp.adapter.config;

import java.time.Duration;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/**
 * {@code syncbridge.erp.*} (docs/19 §4.2). The API key comes from SSM in AWS and {@code ERP_API_KEY} locally; it has no
 * default.
 */
@ConfigurationProperties("syncbridge.erp")
public record ErpProperties(
        @DefaultValue("http://localhost:8090/erp/v1") String baseUrl,
        @DefaultValue("") String apiKey,
        @DefaultValue("2s") Duration connectTimeout,
        @DefaultValue("5s") Duration readTimeout,
        @DefaultValue("10") int bulkhead,
        @DefaultValue Resilience resilience,
        @DefaultValue Commands commands,
        @DefaultValue Events events) {

    /** WF-07 intake from QUE-03: off until T-5.3 enables it in the {@code consumer} and {@code all} profiles. */
    public record Events(
            @DefaultValue("false") boolean enabled,
            @DefaultValue("true") boolean autoStart,
            @DefaultValue("10") int maxMessages,
            @DefaultValue("20") int waitSeconds,
            @DefaultValue("250ms") Duration idlePoll,
            @DefaultValue("5s") Duration sqsCallTimeout,
            @DefaultValue({"30s", "2m", "10m", "30m"}) List<Duration> retryDelays) {
    }

    /** docs/12 §3.3: bulkhead wait, in-call retry (2 retries, 100 ms then 400 ms, jitter) and the circuit breaker. */
    public record Resilience(
            @DefaultValue("5s") Duration bulkheadMaxWait,
            @DefaultValue("3") int retryAttempts,
            @DefaultValue("100ms") Duration retryFirstWait,
            @DefaultValue("4.0") double retryMultiplier,
            @DefaultValue("0.2") double retryJitter,
            @DefaultValue("20") int windowSize,
            @DefaultValue("10") int minimumCalls,
            @DefaultValue("50") float failureRatePercent,
            @DefaultValue("3s") Duration slowCall,
            @DefaultValue("50") float slowCallRatePercent,
            @DefaultValue("30s") Duration openDuration,
            @DefaultValue("3") int halfOpenCalls) {
    }

    /** WF-06 consumer: {@code enabled} in the {@code consumer} and {@code all} profiles. */
    public record Commands(
            @DefaultValue("false") boolean enabled,
            @DefaultValue("true") boolean autoStart,
            @DefaultValue("10") int workers,
            @DefaultValue("10") int maxMessages,
            @DefaultValue("20") int waitSeconds,
            @DefaultValue("250ms") Duration idlePoll,
            @DefaultValue("5s") Duration sqsCallTimeout,
            @DefaultValue({"30s", "2m", "10m", "30m"}) List<Duration> retryDelays) {
    }
}
