package dev.syncbridge.platform.api;

import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * A dry-run preview of a recovery mutation (FR-44, docs/11 §2.10): whether the real call would be accepted now, what
 * would block it, what it would do, and the risk of repeating a business effect. Built from hub state only.
 */
public record DryRun(boolean dryRun, boolean allowed, @Nullable Blocked blockedBy, List<String> effects, Risk risk,
                     String riskReason) {

    public enum Risk { NONE, IDEMPOTENT_REPLAY, MAY_LEAVE_DRIFT }

    /** The problem code the real call would return and the item that blocks it. */
    public record Blocked(String code, String detail) {
    }

    public static DryRun allowed(List<String> effects, Risk risk, String riskReason) {
        return new DryRun(true, true, null, List.copyOf(effects), risk, riskReason);
    }

    public static DryRun blocked(String code, String detail) {
        return new DryRun(true, false, new Blocked(code, detail), List.of(), Risk.NONE, "Nothing would happen.");
    }
}
