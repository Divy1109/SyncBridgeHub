package dev.syncbridge.sync.domain;

import java.time.Duration;
import java.time.Instant;
import org.jspecify.annotations.Nullable;

/**
 * The three-way field-group decision of docs/13 §6.2 (FR-12, ADR-0012) as a pure function. It compares the base
 * (last value both sides held), the incoming value and the other side's last known value; when both sides changed
 * differently the group's policy decides, and {@code LAST_WRITER_WINS} within the skew tolerance escalates to review.
 * No value is dropped: every incoming value is either written, recorded with an open case, or already agreed.
 */
public final class ConflictResolver {

    private ConflictResolver() {
    }

    /**
     * @param caseOpen whether a {@code FIELD_CONFLICT} case is open for this record and group; while it is, a new
     *                 differing change only updates the case (the operator decides), and agreement supersedes it
     */
    public static Resolution resolve(FieldPolicy policy, GroupState state, GroupChange change, boolean caseOpen) {
        Side from = change.from();
        Side to = from.other();
        SideState incoming = SideState.of(change);
        SideState known = state.side(from);
        SideState other = state.side(to);

        PendingWrite toThisSide = state.pendingTo(from);
        if (toThisSide != null && toThisSide.hash().equals(change.hash())) {
            GroupState confirmed = state.withSide(from, incoming).confirm(from, change.hash());
            return new Resolution(Resolution.Kind.CONFIRMED, confirmed, null, null,
                    from + " confirmed the hub's write");
        }
        if (known != null && known.hash().equals(change.hash())) {
            return new Resolution(Resolution.Kind.NO_CHANGE, state, null, null, "same value as last seen on " + from);
        }
        SideState.HubWrite hub = known == null ? null : known.hubWrite();
        if (hub != null && hub.hash().equals(change.hash())) {
            // FC-50: the hub's own write reaching us after a change it overwrote; not this side agreeing
            return new Resolution(Resolution.Kind.NO_CHANGE, state, null, null, "the hub's own write to " + from);
        }
        GroupState recorded = state.withSide(from, incoming);
        if (!policy.enabled() || !policy.direction().allows(from)) {
            return new Resolution(Resolution.Kind.RECORDED_ONLY, recorded, null, null,
                    policy.enabled() ? "policy direction " + policy.direction() + " does not propagate from " + from
                            : "policy disabled");
        }
        if (hub != null && change.sourceTs() != null && !change.sourceTs().isAfter(Instant.parse(hub.at()))) {
            return overwritten(policy, state, change, hub, caseOpen);
        }
        if (caseOpen) {
            if (other != null && other.hash().equals(change.hash())) {
                return converged(recorded, change);
            }
            return conflict(recorded, policy.strategy(), "a case is open for " + policy.fieldGroup());
        }
        if (change.hash().equals(state.baseHash())) {
            if (state.pendingTo(to) != null) {
                // reverted before the other side confirmed: the pending write must not land; send the base instead
                PendingWrite write = new PendingWrite(to, change.hash(), change.values());
                return new Resolution(Resolution.Kind.APPLIED, recorded.withoutPending().withPending(write), write,
                        null, from + " reverted to the base before " + to + " confirmed");
            }
            return new Resolution(Resolution.Kind.NO_CHANGE, recorded, null, null, "value equals the base");
        }
        // a write still pending to the other side that equals the base (an operator's resolution, API-23, sets the
        // base to the chosen value before both sides hold it) counts as the other side already holding the base
        PendingWrite toOther = state.pendingTo(to);
        boolean otherChanged = other != null && !other.hash().equals(state.baseHash())
                && !(toOther != null && toOther.hash().equals(state.baseHash()));
        if (!otherChanged) {
            PendingWrite write = new PendingWrite(to, change.hash(), change.values());
            return new Resolution(Resolution.Kind.APPLIED, recorded.withoutPending().withPending(write), write, null,
                    "only " + from + " changed since the base");
        }
        if (other.hash().equals(change.hash())) {
            return converged(recorded, change);
        }
        return switch (policy.strategy()) {
            case MANUAL_REVIEW -> conflict(recorded, Strategy.MANUAL_REVIEW, "policy is MANUAL_REVIEW");
            case SOURCE_OF_TRUTH -> decide(recorded, change, other, policy.sourceOfTruth() == from,
                    Strategy.SOURCE_OF_TRUTH, "source of truth is " + policy.sourceOfTruth());
            case LAST_WRITER_WINS -> lastWriter(policy.skewTolerance(), recorded, change, other);
        };
    }

    private static Resolution lastWriter(Duration tolerance, GroupState recorded, GroupChange change,
                                         @Nullable SideState other) {
        Instant mine = change.sourceTs();
        Instant theirs = other == null || other.sourceTs() == null ? null : Instant.parse(other.sourceTs());
        if (mine == null || theirs == null) {
            return conflict(recorded, Strategy.LAST_WRITER_WINS, "a source timestamp is missing");
        }
        Duration gap = Duration.between(theirs, mine).abs();
        if (gap.compareTo(tolerance) <= 0) {
            return conflict(recorded, Strategy.LAST_WRITER_WINS,
                    "changes " + gap.toMillis() + " ms apart, within the " + tolerance.toMillis() + " ms tolerance");
        }
        return decide(recorded, change, other, mine.isAfter(theirs), Strategy.LAST_WRITER_WINS,
                "the later change wins (" + gap.toMillis() + " ms apart)");
    }

    /**
     * FC-50: {@code change} was committed before the hub's write {@code hub} replaced it on its side, so that side no
     * longer holds it. It is judged against the change the hub wrote (the other side's), as if seen in time: within
     * the tolerance a case opens; a clearly later change wins and is written to both sides; a clearly earlier one is
     * superseded and nothing is written. Unknown origin or an open case: review.
     */
    private static Resolution overwritten(FieldPolicy policy, GroupState state, GroupChange change,
                                          SideState.HubWrite hub, boolean caseOpen) {
        Side from = change.from();
        Side to = from.other();
        SideState other = state.side(to);
        GroupState recorded = state.withSide(from, SideState.of(change).overwrittenBy(hub));
        String why = "overwritten by the hub's write to " + from + " at " + hub.at();
        if (caseOpen) {
            return conflict(recorded, policy.strategy(), why + "; a case is open for " + policy.fieldGroup());
        }
        if (other == null || !other.hash().equals(hub.hash())) {
            return conflict(recorded, policy.strategy(), why + "; the written value is not " + to + "'s");
        }
        if (other.hash().equals(change.hash())) {
            return new Resolution(Resolution.Kind.NO_CHANGE, state, null, null, why + "; same value");
        }
        return switch (policy.strategy()) {
            case MANUAL_REVIEW -> conflict(recorded, Strategy.MANUAL_REVIEW, why + "; policy is MANUAL_REVIEW");
            case SOURCE_OF_TRUTH -> policy.sourceOfTruth() == from
                    ? onBothSides(recorded, change, why + "; source of truth is " + from)
                    : new Resolution(Resolution.Kind.NO_CHANGE, state, null, null,
                            why + "; source of truth is " + to);
            case LAST_WRITER_WINS -> {
                Instant mine = java.util.Objects.requireNonNull(change.sourceTs());
                Instant theirs = other.sourceTs() == null ? null : Instant.parse(other.sourceTs());
                if (theirs == null) {
                    yield conflict(recorded, Strategy.LAST_WRITER_WINS, why + "; a source timestamp is missing");
                }
                Duration gap = Duration.between(theirs, mine).abs();
                if (gap.compareTo(policy.skewTolerance()) <= 0) {
                    yield conflict(recorded, Strategy.LAST_WRITER_WINS, why + "; changes " + gap.toMillis()
                            + " ms apart, within the " + policy.skewTolerance().toMillis() + " ms tolerance");
                }
                yield mine.isAfter(theirs)
                        ? onBothSides(recorded, change, why + "; the later change wins (" + gap.toMillis()
                                + " ms apart)")
                        : new Resolution(Resolution.Kind.NO_CHANGE, state, null, null, why + "; a later " + to
                                + " change (" + gap.toMillis() + " ms after it) was already written");
            }
        };
    }

    /** The overwritten change wins: it goes to the other side and back to its own, which holds the hub's write. */
    private static Resolution onBothSides(GroupState recorded, GroupChange change, String why) {
        Side from = change.from();
        PendingWrite back = new PendingWrite(from, change.hash(), change.values());
        PendingWrite across = new PendingWrite(from.other(), change.hash(), change.values());
        return new Resolution(Resolution.Kind.INCOMING_WINS, recorded.withoutPending().withPending(across)
                .withPending(back), back, null, why);
    }

    private static Resolution decide(GroupState recorded, GroupChange change, @Nullable SideState other,
                                     boolean incomingWins, Strategy strategy, String why) {
        Side from = change.from();
        if (incomingWins) {
            PendingWrite write = new PendingWrite(from.other(), change.hash(), change.values());
            return new Resolution(Resolution.Kind.INCOMING_WINS, recorded.withoutPending().withPending(write), write,
                    null, why);
        }
        if (other == null || other.values() == null) {
            // the winner's values are unknown here, so they cannot be written back: review instead of guessing
            return conflict(recorded, strategy, why + ", but " + from.other() + "'s values are not known");
        }
        PendingWrite write = new PendingWrite(from, other.hash(), other.values());
        return new Resolution(Resolution.Kind.OTHER_WINS, recorded.withoutPending().withPending(write), write, null,
                why);
    }

    private static Resolution converged(GroupState recorded, GroupChange change) {
        return new Resolution(Resolution.Kind.CONVERGED, recorded.withoutPending().withBase(change.hash(),
                change.values()), null, null, "both sides hold the same value");
    }

    private static Resolution conflict(GroupState recorded, Strategy strategy, String why) {
        // a write still pending to either side is withdrawn: neither value may overwrite the other until decided
        return new Resolution(Resolution.Kind.CONFLICT, recorded.withoutPending(), null, strategy, why);
    }
}
