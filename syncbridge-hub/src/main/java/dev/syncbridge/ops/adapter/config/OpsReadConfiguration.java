package dev.syncbridge.ops.adapter.config;

import dev.syncbridge.ingest.api.IngestReads;
import dev.syncbridge.messaging.api.MessagingReads;
import dev.syncbridge.messaging.api.QueueDepths;
import dev.syncbridge.ops.application.OpsGauges;
import dev.syncbridge.ops.application.OpsReads;
import dev.syncbridge.platform.api.ClockPort;
import dev.syncbridge.platform.api.FlowControl;
import dev.syncbridge.platform.api.PlatformReads;
import dev.syncbridge.recon.api.ReconReads;
import dev.syncbridge.saga.api.SagaReads;
import dev.syncbridge.salesforce.api.GovernorReads;
import dev.syncbridge.sfwriter.api.SfWriteReads;
import dev.syncbridge.sync.api.SyncReads;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Clock;
import java.time.Duration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
class OpsReadConfiguration {

    @Bean
    OpsReads opsReads(PlatformReads platform, MessagingReads messaging, QueueDepths queues, IngestReads ingest,
                      SyncReads sync, SagaReads sagas, SfWriteReads writes, ReconReads recon, GovernorReads governor,
                      FlowControl flows, Clock clock, OpsApiProperties p, org.springframework.core.env.Environment env) {
        var binder = org.springframework.boot.context.properties.bind.Binder.get(env);
        var durations = org.springframework.boot.context.properties.bind.Bindable.listOf(Duration.class);
        var defaults = java.util.List.of(Duration.ofSeconds(30), Duration.ofMinutes(2), Duration.ofMinutes(10),
                Duration.ofMinutes(30));
        var commands = binder.bind("syncbridge.erp.commands.retry-delays", durations).orElse(defaults);
        var events = binder.bind("syncbridge.erp.events.retry-delays", durations).orElse(defaults);
        var settle = binder.bind("syncbridge.recon.settle", Duration.class).orElse(Duration.ofMinutes(15));
        return new OpsReads(platform, messaging, queues, ingest, sync, sagas, writes, recon, governor, flows, clock,
                p.statusCache(), java.util.Map.of(
                        "commandRetrySeconds", commands.stream().map(Duration::toSeconds).toList(),
                        "eventRetrySeconds", events.stream().map(Duration::toSeconds).toList(),
                        "settleSeconds", settle.toSeconds()));
    }

    /** docs/16 §3.1: listener lag, inbox and outbox ages, quarantined, reconciliation age, paused-flow age. */
    @Bean
    OpsGauges opsGauges(IngestReads ingest, MessagingReads messaging, ReconReads recon, FlowControl flows,
                        ClockPort clock, MeterRegistry meters) {
        OpsGauges gauges = new OpsGauges(ingest, messaging, recon, flows, clock, Duration.ofSeconds(30));
        gauges.bindTo(meters);
        return gauges;
    }
}
