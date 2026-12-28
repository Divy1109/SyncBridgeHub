package dev.syncbridge.recon.port;

import dev.syncbridge.recon.domain.DiffType;
import dev.syncbridge.recon.domain.ReconDiff;
import dev.syncbridge.recon.domain.ReconRun;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** ENT-15 and ENT-16 access. Status changes are conditional updates ({@code WHERE status = :from}). */
public interface ReconRepository {

    /** Database time: sync records and leases are stamped with it (docs/13 §2). */
    Instant databaseNow();

    /** The OPEN diff for this drift, if one is open. */
    Optional<ReconDiff> openFor(String entity, String recordKey, DiffType type, @Nullable String fieldGroup);

    /** False when another run is RUNNING ({@code ux_recon_single_running}). */
    boolean insertRun(ReconRun run);

    Optional<ReconRun> findRun(UUID id);

    List<ReconRun> recentRuns(int limit);

    /** Start of the last COMPLETED run, or of the last COMPLETED full run. */
    Optional<Instant> lastCompletedStart(boolean fullOnly);

    boolean finishRun(UUID id, ReconRun.Status status, ReconRun.Counters counters, @Nullable String errorCode);

    /** Inserts an OPEN diff; false when the same drift is already open or being repaired ({@code ux_recon_diff_open}). */
    boolean insertDiff(ReconDiff diff);

    Optional<ReconDiff> findDiff(UUID id);

    List<ReconDiff> diffsOf(UUID runId);

    /** Diffs in {@code status}, oldest change first. */
    List<ReconDiff> inStatus(ReconDiff.Status status, int limit);

    /** OPEN diffs of {@code type} for the record's group become AUTO_RESOLVED (both sides agree again). */
    int autoResolve(String entity, String recordKey, DiffType type, @Nullable String fieldGroup);

    /**
     * Moves a diff from {@code from} to {@code to}. {@code repairRef}, {@code actionedBy} and {@code reason} are kept
     * when null; {@code verification}, when given, is stored as {@code details.verification} and sets
     * {@code verified_at}.
     */
    /**
     * FC-46: {@code REPAIR_QUEUED → REPAIR_FAILED} with Salesforce's error in {@code details.repairFailure}, which
     * API-29 returns; the operator's reason is kept.
     */
    boolean repairWriteFailed(UUID id, @Nullable String code, @Nullable String message);

    boolean changeStatus(UUID id, ReconDiff.Status from, ReconDiff.Status to, @Nullable String repairRef,
                         @Nullable String actionedBy, @Nullable String reason,
                         @Nullable Map<String, @Nullable Object> verification);
}
