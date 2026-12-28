package dev.syncbridge.messaging.application;

import java.time.Duration;

/** WF-05: claim ≤ 10 heads, 30 s lease, poll 250 ms with idle back-off to 2 s, send back-off 1 s → 5 min. */
public record RelaySettings(int batchSize, Duration lease, Duration poll, Duration idleMax, Duration retryInitial,
                            Duration retryMax) {
}
