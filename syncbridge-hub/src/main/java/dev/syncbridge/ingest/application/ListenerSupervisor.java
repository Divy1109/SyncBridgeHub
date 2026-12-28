package dev.syncbridge.ingest.application;

import dev.syncbridge.ingest.port.ChangeStream;
import dev.syncbridge.ingest.port.ChangeStreamHandler;
import dev.syncbridge.ingest.port.ChangeStreamPort;
import dev.syncbridge.ingest.port.CheckpointRepository;
import dev.syncbridge.ingest.port.ReplayId;
import dev.syncbridge.ingest.port.StartPosition;
import dev.syncbridge.ingest.port.StreamEvent;
import dev.syncbridge.messaging.api.InboxWriter;
import dev.syncbridge.platform.api.InstanceId;
import dev.syncbridge.platform.api.LeaseGrant;
import dev.syncbridge.platform.api.LeaseService;
import dev.syncbridge.platform.api.LoopHeartbeats;
import dev.syncbridge.platform.domain.ErrorCode;
import dev.syncbridge.platform.domain.SyncBridgeException;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.locks.ReentrantLock;
import java.util.random.RandomGenerator;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The {@code listener} role (CMP-02, WF-01, WF-15): holds lease {@code listener}, opens one stream per allow-listed
 * channel while it leads, stores every batch in TX-01 before asking for more, and reconnects from the checkpoint
 * with exponential back-off and full jitter (1 s → 60 s) after any stream failure. Losing the lease, or a fenced
 * checkpoint write, closes every stream at once.
 */
public class ListenerSupervisor {

    public static final String LEASE = "listener";
    private static final Logger log = LoggerFactory.getLogger(ListenerSupervisor.class);

    /** Waits between TX-01 retries (blocking the stream's callback thread is intended: no more events meanwhile). */
    @FunctionalInterface
    public interface Pause {
        void pause(Duration d);
    }

    private final LeaseService leases;
    private final ChangeStreamPort streams;
    private final ListenerBatchService batches;
    private final CheckpointRepository checkpoints;
    private final LoopHeartbeats heartbeats;
    private final InstanceId instance;
    private final ListenerSettings settings;
    private final ScheduledExecutorService scheduler;
    private final MeterRegistry meters;
    private final RandomGenerator random;
    private final Pause pause;
    private final Map<String, ChannelListener> channels = new LinkedHashMap<>();
    /** Not {@code synchronized}: lease and checkpoint calls run under it, and a monitor would pin the carrier. */
    private final ReentrantLock lock = new ReentrantLock();
    private volatile long epoch = -1;
    private @Nullable ScheduledFuture<?> ticker;

    public ListenerSupervisor(LeaseService leases, ChangeStreamPort streams, ListenerBatchService batches,
                              CheckpointRepository checkpoints, InstanceId instance, ListenerSettings settings,
                              ScheduledExecutorService scheduler, MeterRegistry meters, RandomGenerator random,
                              Pause pause, LoopHeartbeats heartbeats) {
        this.heartbeats = heartbeats;
        this.leases = leases;
        this.streams = streams;
        this.batches = batches;
        this.checkpoints = checkpoints;
        this.instance = instance;
        this.settings = settings;
        this.scheduler = scheduler;
        this.meters = meters;
        this.random = random;
        this.pause = pause;
        settings.channels().forEach(c -> channels.put(c, new ChannelListener(c)));
    }

    /** Starts the lease loop (renew every {@code renewInterval}). */
    public void start() {
        lock.lock();
        try {
            if (ticker == null) {
                ticker = scheduler.scheduleWithFixedDelay(heartbeats.beating("listener", this::tick), 0,
                        settings.renewInterval().toMillis(), TimeUnit.MILLISECONDS);
            }
        } finally {
            lock.unlock();
        }
    }

    /** Graceful stop: close streams and give the lease up so a standby takes over at once. */
    public void shutdown() {
        lock.lock();
        try {
            boolean leading = epoch >= 0;
            halt();
            if (leading) {
                try {
                    leases.release(LEASE);
                } catch (RuntimeException e) {
                    log.warn("could not release lease {}: {}", LEASE, e.toString());
                }
            }
        } finally {
            lock.unlock();
        }
    }

    /** Stops without releasing the lease, as a crashed process would (tests of takeover, FC-21). */
    public void halt() {
        lock.lock();
        try {
            if (ticker != null) {
                ticker.cancel(false);
                ticker = null;
            }
            channels.values().forEach(ChannelListener::stop);
            epoch = -1; // a restarted process knows no epoch; the next tick re-acquires (or renews) and resubscribes
        } finally {
            lock.unlock();
        }
    }

    public boolean isLeader() {
        return epoch >= 0;
    }

    public long epoch() {
        return epoch;
    }

    /** One lease round: acquire or renew; start streams on gaining leadership, stop them on losing it. */
    public void tick() {
        lock.lock();
        try {
            Optional<LeaseGrant> grant;
            try {
                grant = leases.tryAcquire(LEASE, settings.leaseTtl());
            } catch (RuntimeException e) {
                log.warn("lease {} renewal failed, stopping streams: {}", LEASE, e.toString());
                grant = Optional.empty();
            }
            if (grant.isPresent()) {
                long granted = grant.get().epoch();
                if (granted != epoch) {
                    channels.values().forEach(ChannelListener::stop);
                    epoch = granted;
                    log.info("listener leadership acquired by {} (epoch {})", instance, granted);
                    channels.values().forEach(c -> c.start(granted));
                }
            } else if (epoch >= 0) {
                log.warn("listener leadership lost by {} (epoch {})", instance, epoch);
                channels.values().forEach(ChannelListener::stop);
                epoch = -1;
            }
        } finally {
            lock.unlock();
        }
    }

    private void lostLeadership(long fencedEpoch) {
        lock.lock();
        try {
            if (epoch == fencedEpoch) {
                log.warn("listener epoch {} fenced out; stopping streams", fencedEpoch);
                channels.values().forEach(ChannelListener::stop);
                epoch = -1;
            }
        } finally {
            lock.unlock();
        }
    }

    private final class ChannelListener {
        private final String channel;
        private final ReentrantLock lock = new ReentrantLock();
        private long streamEpoch = -1;
        private boolean running;
        private boolean resumeFromLatest;
        private int generation;
        private int consecutiveFailures;
        private @Nullable ChangeStream stream;
        private @Nullable ScheduledFuture<?> reconnect;

        ChannelListener(String channel) {
            this.channel = channel;
        }

        void start(long leaderEpoch) {
            lock.lock();
            try {
                streamEpoch = leaderEpoch;
                running = true;
                consecutiveFailures = 0;
                connect();
            } finally {
                lock.unlock();
            }
        }

        void stop() {
            lock.lock();
            try {
                running = false;
                generation++;
                if (reconnect != null) {
                    reconnect.cancel(false);
                    reconnect = null;
                }
                if (stream != null) {
                    stream.cancel();
                    stream = null;
                }
            } finally {
                lock.unlock();
            }
        }

        private void connect() {
            lock.lock();
            try {
                reconnect = null;
                if (!running) {
                    return;
                }
                int gen = ++generation;
                StartPosition start;
                try {
                    start = resumeFromLatest ? StartPosition.latest() : checkpoints.find(channel)
                            .map(c -> StartPosition.after(c.replayId()))
                            .orElseGet(() -> new StartPosition(settings.firstStart(), null));
                    resumeFromLatest = false;
                    stream = streams.subscribe(channel, start, settings.batchSize(), new Handler(gen));
                    log.info("subscribed to {} from {} (epoch {})", channel, start.kind(), streamEpoch);
                } catch (RuntimeException e) {
                    log.warn("subscribe to {} failed: {}", channel, e.toString());
                    scheduleReconnect();
                }
            } finally {
                lock.unlock();
            }
        }

        private void scheduleReconnect() {
            lock.lock();
            try {
                if (!running || reconnect != null) {
                    return;
                }
                stream = null;
                consecutiveFailures++;
                meters.counter("syncbridge.listener.reconnects", "channel", channel).increment();
                if (consecutiveFailures == settings.reconnectAlarmAfter()) {
                    markState("RECONNECTING");
                }
                long delay = backoffMillis(consecutiveFailures);
                log.warn("reconnecting {} in {} ms (failure {})", channel, delay, consecutiveFailures);
                reconnect = scheduler.schedule(this::connect, delay, TimeUnit.MILLISECONDS);
            } finally {
                lock.unlock();
            }
        }

        /** Full jitter: uniform in [0, min(max, initial × 2^(n-1))]. */
        private long backoffMillis(int failures) {
            long cap = settings.backoffMax().toMillis();
            long base = settings.backoffInitial().toMillis() << Math.min(failures - 1, 20);
            long ceiling = Math.min(cap, base);
            return ceiling <= 0 ? 0 : random.nextLong(ceiling + 1);
        }

        private void markState(String state) {
            try {
                checkpoints.markState(channel, state, streamEpoch, instance.value());
            } catch (RuntimeException e) {
                log.warn("could not mark {} {}: {}", channel, state, e.toString());
            }
        }

        private boolean current(int gen) {
            lock.lock();
            try {
                return running && gen == generation;
            } finally {
                lock.unlock();
            }
        }

        private final class Handler implements ChangeStreamHandler {
            private final int gen;

            Handler(int gen) {
                this.gen = gen;
            }

            @Override
            public void onEvents(List<StreamEvent> events, ReplayId latest) {
                if (!current(gen) || events.isEmpty()) {
                    return;
                }
                if (persist(() -> {
                    InboxWriter.Result r = batches.storeBatch(channel, events, streamEpoch, instance.value());
                    meters.counter("syncbridge.listener.events.received", "channel", channel).increment(r.inserted());
                })) {
                    lock.lock();
                    try {
                        consecutiveFailures = 0;
                        if (current(gen) && stream != null) {
                            stream.request(events.size()); // WF-01 step 6: more only after the commit
                        }
                    } finally {
                        lock.unlock();
                    }
                }
            }

            @Override
            public void onKeepAlive(ReplayId latest) {
                if (current(gen)) {
                    persist(() -> batches.storeKeepAlive(channel, latest, streamEpoch, instance.value()));
                }
            }

            @Override
            public void onFailure(SyncBridgeException failure) {
                if (!current(gen)) {
                    return;
                }
                if (failure.code() == ErrorCode.SF_REPLAY_INVALID) {
                    // FR-04 gap: the stored position is outside retention. Open the backfill of
                    // [last_event_commit_ts − 5 min, now] first, then resume from LATEST (WF-09 steps 1–2).
                    log.error("replay ID of {} rejected ({}); gap detected, backfilling and resuming from LATEST",
                            channel, failure.getMessage());
                    meters.counter("syncbridge.listener.gaps", "channel", channel).increment();
                    markState("GAP_DETECTED");
                    persist(() -> batches.openReplayGap(channel));
                    lock.lock();
                    try {
                        resumeFromLatest = true;
                    } finally {
                        lock.unlock();
                    }
                }
                scheduleReconnect();
            }

            /** Runs TX-01 with retries after 1 s, 2 s, 4 s; then closes the stream and reconnects from the checkpoint. */
            private boolean persist(Runnable tx) {
                for (int attempt = 0; ; attempt++) {
                    try {
                        tx.run();
                        return true;
                    } catch (LostLeadershipException e) {
                        lostLeadership(streamEpoch);
                        return false;
                    } catch (RuntimeException e) {
                        if (!current(gen)) {
                            return false;
                        }
                        if (attempt >= settings.dbRetryDelays().size()) {
                            log.error("TX-01 on {} failed {} times, reconnecting from checkpoint: {}", channel,
                                    attempt + 1, e.toString());
                            lock.lock();
                            try {
                                if (stream != null) {
                                    stream.cancel();
                                }
                            } finally {
                                lock.unlock();
                            }
                            scheduleReconnect();
                            return false;
                        }
                        log.warn("TX-01 on {} failed, retrying: {}", channel, e.toString());
                        pause.pause(settings.dbRetryDelays().get(attempt));
                    }
                }
            }
        }
    }
}
