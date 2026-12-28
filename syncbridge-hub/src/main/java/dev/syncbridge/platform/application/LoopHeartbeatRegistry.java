package dev.syncbridge.platform.application;

import dev.syncbridge.platform.api.LoopHeartbeats;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * In-process heartbeats of this process's loops; the gauge {@code syncbridge.loops.heartbeat.max.age.seconds} reads
 * {@link #maxAgeSeconds()}. Only loops that have beaten once count, so a role that runs no loop reports 0.
 */
public class LoopHeartbeatRegistry implements LoopHeartbeats {

    private final Map<String, Instant> lastBeat = new ConcurrentHashMap<>();
    private final Clock clock;

    public LoopHeartbeatRegistry(Clock clock) {
        this.clock = clock;
    }

    @Override
    public void beat(String loop) {
        lastBeat.put(loop, clock.instant());
    }

    /** Seconds since the stalest loop's last beat; 0 when no loop has beaten. */
    public long maxAgeSeconds() {
        Instant now = clock.instant();
        return lastBeat.values().stream()
                .mapToLong(t -> Math.max(0, Duration.between(t, now).toSeconds()))
                .max().orElse(0);
    }

    /** Name and age of every loop, for the log line of a stalled loop and for tests. */
    public Map<String, Long> ages() {
        Instant now = clock.instant();
        Map<String, Long> out = new java.util.TreeMap<>();
        lastBeat.forEach((k, t) -> out.put(k, Math.max(0, Duration.between(t, now).toSeconds())));
        return out;
    }
}
