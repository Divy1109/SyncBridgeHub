package dev.syncbridge.sync.application;

import java.time.Duration;

/** WF-02 limits: 4 workers per process (CR-10), claims of up to 20 heads, 60 s lease, 250 ms idle poll. */
public record InboxProcessorSettings(int workers, int claimBatch, Duration lease, Duration idlePoll,
                                     boolean fetchAvailable) {
}
