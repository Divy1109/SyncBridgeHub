package dev.syncbridge.platform.adapter.config;

import dev.syncbridge.platform.application.LoopHeartbeatRegistry;
import io.micrometer.cloudwatch2.CloudWatchMeterRegistry;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.Meter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Tag;
import io.micrometer.core.instrument.config.MeterFilter;
import io.micrometer.core.instrument.config.MeterFilterReply;
import java.time.Clock;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.micrometer.metrics.autoconfigure.MeterRegistryCustomizer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Metrics that leave the process (ADR-0014, docs/16 §3.1). Every meter stays in the local registries; the CloudWatch
 * registry keeps only the allow-list, with only the listed tags and an {@code environment} tag, so the exported
 * series stay at 30.
 */
@Configuration(proxyBeanMethods = false)
class MetricsExportConfiguration {

    /** docs/16 §3.1: exported metric → the tags it keeps (each tag combination is one CloudWatch series). */
    static final Map<String, Set<String>> CLOUDWATCH_ALLOW_LIST = Map.ofEntries(
            Map.entry("syncbridge.listener.lag.seconds", Set.of("channel")),
            Map.entry("syncbridge.inbox.oldest.age.seconds", Set.of()),
            Map.entry("syncbridge.inbox.quarantined", Set.of()),
            Map.entry("syncbridge.inbox.processed", Set.of("outcome")),
            Map.entry("syncbridge.outbox.oldest.age.seconds", Set.of()),
            Map.entry("syncbridge.dlq.open", Set.of()),
            Map.entry("syncbridge.saga.stuck", Set.of()),
            Map.entry("syncbridge.saga.completed", Set.of("outcome")),
            Map.entry("syncbridge.erp.circuit.open", Set.of()),
            Map.entry("syncbridge.sf.write.failed", Set.of()),
            Map.entry("syncbridge.sf.api.calls", Set.of("lane")),
            Map.entry("syncbridge.governor.remaining.share.percent", Set.of()),
            Map.entry("syncbridge.governor.limit.paused", Set.of()),
            Map.entry("syncbridge.sf.event.deliveries.used.percent", Set.of()),
            Map.entry("syncbridge.recon.last.success.age.hours", Set.of()),
            Map.entry("syncbridge.flows.paused.max.age.seconds", Set.of()),
            Map.entry("syncbridge.loops.heartbeat.max.age.seconds", Set.of()),
            Map.entry("syncbridge.certificates.min.days.left", Set.of()),
            Map.entry("syncbridge.api.requests", Set.of()),
            Map.entry("syncbridge.api.server.errors", Set.of()),
            Map.entry("syncbridge.api.auth.failures", Set.of()));

    /** The {@code LoopHeartbeats} port of every module's loops (ALR-16). */
    @Bean
    LoopHeartbeatRegistry loopHeartbeats(Clock clock, MeterRegistry meters) {
        LoopHeartbeatRegistry registry = new LoopHeartbeatRegistry(clock);
        Gauge.builder("syncbridge.loops.heartbeat.max.age.seconds", registry, LoopHeartbeatRegistry::maxAgeSeconds)
                .description("Seconds since the stalest polling loop last beat (ALR-16)")
                .register(meters);
        return registry;
    }

    @Bean
    MeterRegistryCustomizer<CloudWatchMeterRegistry> cloudWatchAllowList(
            @Value("${syncbridge.environment}") String environment) {
        return registry -> registry.config()
                .commonTags(List.of(Tag.of("environment", environment)))
                .meterFilter(allowListFilter());
    }

    /** Denies meters off the list and drops their other tags (counters with a dropped tag are summed). */
    static MeterFilter allowListFilter() {
        return new MeterFilter() {
            @Override
            public MeterFilterReply accept(Meter.Id id) {
                return CLOUDWATCH_ALLOW_LIST.containsKey(id.getName()) ? MeterFilterReply.NEUTRAL
                        : MeterFilterReply.DENY;
            }

            @Override
            public Meter.Id map(Meter.Id id) {
                Set<String> keep = CLOUDWATCH_ALLOW_LIST.get(id.getName());
                if (keep == null) {
                    return id;
                }
                return id.replaceTags(id.getTags().stream()
                        .filter(t -> keep.contains(t.getKey()) || t.getKey().equals("environment")).toList());
            }
        };
    }

}
