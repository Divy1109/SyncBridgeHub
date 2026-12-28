package dev.syncbridge.recon.application;

import java.time.Duration;

/**
 * WF-11 settings ({@code syncbridge.recon.*}): page size of both sides, attempts per page, the settle window of the
 * in-flight rule (FR-29), the overlap of an incremental run, how often a full run is due, the run time limit, when a
 * PENDING Opportunity counts as stuck, and how long a queued repair may wait for its outcome.
 */
public record ReconSettings(int pageSize, int pageAttempts, Duration settle, Duration overlap, Duration fullEvery,
                            Duration timeLimit, Duration stuckPending, Duration repairTimeout, int verifyBatch,
                            String corporateCurrency) {
}
