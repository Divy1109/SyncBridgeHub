package dev.syncbridge.messaging.application;

import dev.syncbridge.messaging.api.Destination;
import dev.syncbridge.messaging.port.OutboxRepository.ClaimedOutbox;
import dev.syncbridge.messaging.port.QueuePublisher;
import dev.syncbridge.messaging.port.QueuePublisher.Outgoing;
import dev.syncbridge.messaging.port.QueuePublisher.Result;
import dev.syncbridge.platform.api.LoopHeartbeats;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * WF-05 outbox relay (ADR-0002): claim the unpublished heads of distinct groups (TX-04, committed), send them, then
 * mark each row published or schedule its retry. Only the head of a group is ever in flight, so a group's messages
 * reach the FIFO queue in outbox order (CR-03); a crash between send and mark re-sends with the same deduplication
 * ID ({@code outbox id}), which SQS drops within 5 minutes and the ERP's idempotency records absorb after (FC-02).
 */
public class OutboxRelay {

    private static final Logger log = LoggerFactory.getLogger(OutboxRelay.class);
    private final OutboxClaims claims;
    private final QueuePublisher publisher;
    private final RelaySettings settings;
    private final String workerId;
    private final LoopHeartbeats heartbeats;
    private final MeterRegistry meters;
    private volatile boolean running;
    private Duration idleDelay;

    public OutboxRelay(OutboxClaims claims, QueuePublisher publisher, RelaySettings settings, String workerId,
                       MeterRegistry meters, LoopHeartbeats heartbeats) {
        this.heartbeats = heartbeats;
        this.claims = claims;
        this.publisher = publisher;
        this.settings = settings;
        this.workerId = workerId;
        this.meters = meters;
        this.idleDelay = settings.poll();
    }

    /** One loop per process (CR-10); polls at {@code poll} while busy and backs off to {@code idleMax} when idle. */
    public void start(ScheduledExecutorService scheduler) {
        running = true;
        scheduler.schedule(() -> loop(scheduler), 0, TimeUnit.MILLISECONDS);
    }

    public void stop() {
        running = false;
    }

    private void loop(ScheduledExecutorService scheduler) {
        if (!running) {
            return;
        }
        long delay;
        try {
            delay = pollOnce() > 0 ? settings.poll().toMillis() : nextIdleDelay();
        } catch (RuntimeException e) {
            log.warn("outbox relay poll failed: {}", e.toString());
            delay = nextIdleDelay();
        }
        heartbeats.beat("relay");
        if (running) {
            scheduler.schedule(() -> loop(scheduler), delay, TimeUnit.MILLISECONDS);
        }
    }

    private long nextIdleDelay() {
        idleDelay = idleDelay.multipliedBy(2).compareTo(settings.idleMax()) > 0 ? settings.idleMax()
                : idleDelay.multipliedBy(2);
        return idleDelay.toMillis();
    }

    /** Claims, sends and marks one batch; returns how many rows were claimed. */
    public int pollOnce() {
        List<ClaimedOutbox> claimed = claim();
        if (claimed.isEmpty()) {
            return 0;
        }
        idleDelay = settings.poll();
        Map<String, Result> results = send(claimed);
        for (ClaimedOutbox c : claimed) {
            Result r = results.get(Long.toString(c.id()));
            if (r != null && r.ok()) {
                if (claims.published(c, r.sqsMessageId())) {
                    meters.counter("syncbridge.outbox.published", "type", c.type()).increment();
                }
            } else {
                String error = r == null ? "no result for entry" : r.error();
                claims.failed(c, error == null ? "unknown" : error, retryDelay(c.attempts() + 1));
                meters.counter("syncbridge.outbox.send.failures", "type", c.type()).increment();
                log.warn("outbox {} ({}) send failed (attempt {}): {}", c.id(), c.type(), c.attempts() + 1, error);
            }
        }
        return claimed.size();
    }

    /** Step 1 of TX-04 (exposed so FC-02 can stop between steps). */
    public List<ClaimedOutbox> claim() {
        return claims.claim(settings.batchSize(), settings.lease(), workerId);
    }

    /** Step 2: sends claimed rows grouped by destination; never inside a transaction. */
    public Map<String, Result> send(List<ClaimedOutbox> claimed) {
        Map<Destination, List<Outgoing>> byDestination = new LinkedHashMap<>();
        for (ClaimedOutbox c : claimed) {
            byDestination.computeIfAbsent(c.destination(), d -> new ArrayList<>()).add(new Outgoing(
                    Long.toString(c.id()), c.groupId(), Long.toString(c.id()), c.body(), c.type(), c.correlationId(),
                    c.commandId()));
        }
        Map<String, Result> results = new LinkedHashMap<>();
        byDestination.forEach((destination, batch) -> {
            try {
                publisher.send(destination, batch).forEach(r -> results.put(r.entryId(), r));
            } catch (RuntimeException e) {
                batch.forEach(o -> results.put(o.entryId(), new Result(o.entryId(), null, e.toString())));
            }
        });
        return results;
    }

    Duration retryDelay(int attempt) {
        long ms = settings.retryInitial().toMillis() << Math.min(attempt - 1, 20);
        return Duration.ofMillis(Math.min(ms, settings.retryMax().toMillis()));
    }
}
