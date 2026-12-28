package dev.syncbridge.ingest.application;

import dev.syncbridge.ingest.port.StartPosition;
import java.time.Duration;
import java.util.List;

/**
 * Listener tuning (docs/19 §4.2 {@code syncbridge.listener.*}).
 *
 * @param firstStart where a channel without a checkpoint starts: LATEST in AWS (plus an initial backfill, T-5.5)
 * @param reconnectAlarmAfter consecutive failures after which the channel is marked {@code RECONNECTING}
 */
public record ListenerSettings(List<String> channels, int batchSize, Duration leaseTtl, Duration renewInterval,
                               StartPosition.Kind firstStart, Duration backoffInitial, Duration backoffMax,
                               List<Duration> dbRetryDelays, int reconnectAlarmAfter) {
}
