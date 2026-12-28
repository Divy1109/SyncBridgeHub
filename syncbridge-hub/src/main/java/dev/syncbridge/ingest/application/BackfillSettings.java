package dev.syncbridge.ingest.application;

import java.time.Duration;

/**
 * WF-09 settings: above {@code bulkThreshold} records a run uses Bulk API 2.0; {@code pageSize} rows per Bulk results
 * chunk; a page is tried {@code pageAttempts} times; a Bulk job is polled every {@code bulkPoll} for up to
 * {@code bulkMaxWait}; {@code lease} keeps a run (or a gap row) with its worker; {@code lookBack} widens a gap window
 * before the last good commit (5 min, FR-04); {@code initialWindow} is used when no event was ever received.
 */
public record BackfillSettings(int bulkThreshold, int pageSize, int pageAttempts, Duration bulkPoll,
                               Duration bulkMaxWait, Duration lease, Duration lookBack, Duration initialWindow,
                               int fetchBatch) {
}
