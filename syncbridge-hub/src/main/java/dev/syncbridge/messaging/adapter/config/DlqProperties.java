package dev.syncbridge.messaging.adapter.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

/** {@code syncbridge.dlq.*} (docs/19 §4.2): the WF-12 ingestor, {@code enabled} in the {@code consumer}/{@code all} roles. */
@ConfigurationProperties("syncbridge.dlq")
public record DlqProperties(@DefaultValue Ingestor ingestor) {

    public record Ingestor(
            @DefaultValue("false") boolean enabled,
            @DefaultValue("true") boolean autoStart,
            @DefaultValue("5s") Duration interval,
            @DefaultValue("10") int maxMessages,
            @DefaultValue("30s") Duration leaseTtl,
            @DefaultValue("5s") Duration callTimeout) {
    }
}
