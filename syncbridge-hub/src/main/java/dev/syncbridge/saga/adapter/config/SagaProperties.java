package dev.syncbridge.saga.adapter.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** {@code syncbridge.saga.*} (docs/19 §4.2). */
@ConfigurationProperties("syncbridge.saga")
public record SagaProperties(@DefaultValue("15m") Duration stepDeadline, @DefaultValue Sweeper sweeper) {

    /** WF-14: {@code enabled} in the {@code consumer} and {@code all} profiles. */
    public record Sweeper(
            @DefaultValue("false") boolean enabled,
            @DefaultValue("true") boolean autoStart,
            @DefaultValue("30s") Duration interval,
            @DefaultValue("100") int batch,
            @DefaultValue("90s") Duration leaseTtl) {
    }
}
