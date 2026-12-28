package dev.syncbridge.ops.application;

import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.LoadingCache;
import dev.syncbridge.ingest.api.IngestReads;
import dev.syncbridge.messaging.api.MessagingReads;
import dev.syncbridge.platform.api.ClockPort;
import dev.syncbridge.platform.api.FlowControl;
import dev.syncbridge.recon.api.ReconReads;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.ToDoubleFunction;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The database-backed gauges of the CloudWatch allow-list (docs/16 §3.1), read through the modules' read interfaces
 * and cached for {@code refresh}, so one export step costs at most one round of queries. A failed read gives NaN,
 * which is not exported (the alarm sees missing data).
 */
public final class OpsGauges {

    /** docs/12 INT-01: the channels the listener subscribes to (series {@code channel (3)} in docs/16 §3.1). */
    public static final List<String> CHANNELS = List.of("/data/AccountChangeEvent", "/data/OpportunityChangeEvent",
            "/event/SB_Order_Submitted__e");

    /** One reading of every gauge; NaN where the value is not known. */
    public record Snapshot(Map<String, Double> lagSeconds, double inboxOldestAgeSeconds, double inboxQuarantined,
                           double outboxOldestAgeSeconds, double reconLastSuccessAgeHours,
                           double flowsPausedMaxAgeSeconds) {
        static final Snapshot UNKNOWN = new Snapshot(Map.of(), Double.NaN, Double.NaN, Double.NaN, Double.NaN,
                Double.NaN);
    }

    private static final Logger log = LoggerFactory.getLogger(OpsGauges.class);
    private final IngestReads ingest;
    private final MessagingReads messaging;
    private final ReconReads recon;
    private final FlowControl flows;
    private final ClockPort clock;
    private final LoadingCache<String, Snapshot> cache;

    public OpsGauges(IngestReads ingest, MessagingReads messaging, ReconReads recon, FlowControl flows, ClockPort clock,
                     Duration refresh) {
        this.ingest = ingest;
        this.messaging = messaging;
        this.recon = recon;
        this.flows = flows;
        this.clock = clock;
        this.cache = Caffeine.newBuilder().expireAfterWrite(refresh).build(k -> read());
    }

    /** Registers the gauges on {@code meters}. */
    public void bindTo(MeterRegistry meters) {
        for (String channel : CHANNELS) {
            gauge("syncbridge.listener.lag.seconds", s -> s.lagSeconds().getOrDefault(channel, Double.NaN))
                    .tag("channel", channel).register(meters);
        }
        gauge("syncbridge.inbox.oldest.age.seconds", Snapshot::inboxOldestAgeSeconds).register(meters);
        gauge("syncbridge.inbox.quarantined", Snapshot::inboxQuarantined).register(meters);
        gauge("syncbridge.outbox.oldest.age.seconds", Snapshot::outboxOldestAgeSeconds).register(meters);
        gauge("syncbridge.recon.last.success.age.hours", Snapshot::reconLastSuccessAgeHours).register(meters);
        gauge("syncbridge.flows.paused.max.age.seconds", Snapshot::flowsPausedMaxAgeSeconds).register(meters);
    }

    private Gauge.Builder<OpsGauges> gauge(String name, ToDoubleFunction<Snapshot> value) {
        return Gauge.builder(name, this, g -> value.applyAsDouble(g.snapshot()));
    }

    /** The cached reading (at most {@code refresh} old). */
    public Snapshot snapshot() {
        return cache.get("snapshot");
    }

    Snapshot read() {
        try {
            Instant now = clock.databaseNow(); // the reconciliation and flow timestamps are database time
            Map<String, Double> lag = new HashMap<>();
            for (Map<String, Object> c : ingest.channels()) {
                if (c.get("lagSeconds") instanceof Number n) {
                    lag.put((String) c.get("channel"), n.doubleValue());
                }
            }
            Map<String, Object> backlog = messaging.backlog();
            double reconAge = recon.lastSuccessAt()
                    .map(t -> Duration.between(t, now).toSeconds() / 3600.0).orElse(Double.NaN);
            double paused = flows.all().stream().filter(f -> !f.running())
                    .mapToDouble(f -> Math.max(0, Duration.between(f.changedAt(), now).toSeconds()))
                    .max().orElse(0);
            return new Snapshot(Map.copyOf(lag), number(backlog.get("inboxOldestAgeSeconds")),
                    number(backlog.get("inboxQuarantined")), number(backlog.get("outboxOldestAgeSeconds")),
                    reconAge, paused);
        } catch (RuntimeException e) {
            log.warn("ops gauges read failed: {}", e.toString());
            return Snapshot.UNKNOWN;
        }
    }

    private static double number(Object o) {
        return o instanceof Number n ? n.doubleValue() : Double.NaN;
    }
}
