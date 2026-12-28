package dev.syncbridge.messaging.api;

import dev.syncbridge.platform.domain.ErrorCode;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * Phase 2 of ADR-0007: head-of-key claims and status changes on ENT-01 (CR-02, RC-11).
 * <ul>
 *   <li>{@link #claimHeads} is TX-02 and commits on its own: at most one row per key, only the head (no earlier row of
 *       the key is pending or quarantined), only due rows whose lease is free.</li>
 *   <li>{@link #lockForApply} and {@link #finish} run inside the caller's TX-03 ({@code MANDATORY}); the first locks
 *       the row (lock level 2) and re-validates the lease, the second sets the terminal status.</li>
 *   <li>{@link #fail} runs after TX-03 rolled back, in its own transaction: ENT-13 row, {@code attempts + 1},
 *       back-off or {@code QUARANTINED}.</li>
 * </ul>
 */
public interface InboxClaimer {

    List<InboxClaim> claimHeads(Set<InboxStatus> claimable, int max, Duration lease, String workerId);

    /** Locks the claimed row; throws {@link LeaseLostException} if the lease expired or another worker holds it. */
    void lockForApply(InboxClaim claim);

    /** Sets an ordering-terminal status ({@code PROCESSED, STALE, ECHO, DUPLICATE_BUSINESS_KEY, SKIPPED}). */
    void finish(InboxClaim claim, InboxStatus terminal, @Nullable String note);

    /** Records a failed attempt; returns the row's new status ({@code RECEIVED} with back-off, or {@code QUARANTINED}). */
    InboxStatus fail(InboxClaim claim, ErrorCode code, String message, @Nullable String exceptionType);

    /** API-09 retry: {@code QUARANTINED → RECEIVED}, attempts reset, due now. Returns false if the row is not quarantined. */
    boolean retryQuarantined(long id);

    /** API-09 skip: {@code QUARANTINED → SKIPPED} with a reason; releases the key. */
    boolean skipQuarantined(long id, String reason);
}
