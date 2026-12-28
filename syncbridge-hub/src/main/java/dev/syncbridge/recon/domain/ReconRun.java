package dev.syncbridge.recon.domain;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** ENT-15: one reconciliation run (WF-11). {@code since} null is a full run. */
public record ReconRun(UUID id, Trigger trigger, List<String> scope, @Nullable Instant since, Status status,
                       Counters counters, String requestedBy, @Nullable String reason, @Nullable String errorCode,
                       UUID correlationId, @Nullable Instant startedAt, @Nullable Instant completedAt) {

    public enum Trigger { SCHEDULED, OPERATOR, POST_BACKFILL }

    public enum Status { RUNNING, COMPLETED, FAILED, CANCELLED }

    /** The run's counters (ENT-15). */
    public record Counters(int compared, int diffs, int autoRepaired, int skippedInFlight, int apiCalls) {

        public static final Counters ZERO = new Counters(0, 0, 0, 0, 0);

        public Counters plus(Counters o) {
            return new Counters(compared + o.compared, diffs + o.diffs, autoRepaired + o.autoRepaired,
                    skippedInFlight + o.skippedInFlight, apiCalls + o.apiCalls);
        }
    }

    public ReconRun {
        scope = List.copyOf(scope);
    }

    public boolean full() {
        return since == null;
    }
}
