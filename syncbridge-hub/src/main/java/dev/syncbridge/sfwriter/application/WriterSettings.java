package dev.syncbridge.sfwriter.application;

import java.time.Duration;

/** WF-08 settings: batch ≤ 200, lease 60 s, poll 500 ms, record back-off 5 s doubling to 5 min, 8 attempts. */
public record WriterSettings(int batchMax, Duration lease, Duration poll, Duration retryInitial, Duration retryMax,
                             int maxAttempts) {

    public Duration retryDelay(int attemptsSoFar) {
        Duration d = retryInitial.multipliedBy(1L << Math.min(attemptsSoFar, 16));
        return d.compareTo(retryMax) > 0 ? retryMax : d;
    }
}
