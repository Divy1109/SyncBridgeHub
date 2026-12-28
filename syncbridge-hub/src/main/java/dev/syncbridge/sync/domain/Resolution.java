package dev.syncbridge.sync.domain;

import org.jspecify.annotations.Nullable;

/**
 * What one incoming group change leads to (docs/13 §6.2): the group's next state, at most one write, and whether a
 * conflict case is opened or updated.
 */
public record Resolution(Kind kind, GroupState state, @Nullable PendingWrite write, @Nullable Strategy escalatedBy,
                         String reason) {

    public enum Kind {
        /** The change confirms the hub's own pending write (its echo or the write's success). */
        CONFIRMED,
        /** Nothing new: the value equals the base or what was already known for that side. */
        NO_CHANGE,
        /** Policy disabled or its direction forbids propagating from this side: recorded, not written. */
        RECORDED_ONLY,
        /** Only this side changed since the base: write it to the other side. */
        APPLIED,
        /** Both sides changed to the same value: no write; it becomes the base. */
        CONVERGED,
        /** Both changed differently and the incoming value wins: write it to the other side. */
        INCOMING_WINS,
        /** Both changed differently and the other side's value wins: write it back to this side. */
        OTHER_WINS,
        /** Both changed differently and the policy cannot decide: open or update the case, write nothing. */
        CONFLICT
    }

    public boolean opensOrUpdatesCase() {
        return kind == Kind.CONFLICT;
    }

    /** A case open for this group is settled without an operator: both sides now hold the same value. */
    public boolean supersedesCase() {
        return kind == Kind.CONVERGED;
    }
}
