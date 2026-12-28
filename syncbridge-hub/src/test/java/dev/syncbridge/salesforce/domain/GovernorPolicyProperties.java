package dev.syncbridge.salesforce.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.Combinators;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;
import net.jqwik.api.constraints.DoubleRange;
import net.jqwik.api.constraints.IntRange;

/** ADR-0011 arithmetic and the docs/13 §4.4 state machine as properties (fixed seed; jqwik prints it on failure). */
class GovernorPolicyProperties {

    private static final GovernorPolicy POLICY = new GovernorPolicy(20, 5, 25);

    @Provide
    Arbitrary<ApiUsage> usage() {
        return Combinators.combine(Arbitraries.integers().between(0, 6_000_000),
                Arbitraries.integers().between(0, 5_000_000)).as((used, max) -> new ApiUsage(used, max));
    }

    @Property(tries = 1000, seed = "20261215")
    void refillOverTheHorizonNeverExceedsWhatIsLeftOfTheShare(@ForAll("usage") ApiUsage usage,
                                                              @ForAll @IntRange(min = 1, max = 90) int share) {
        double total = GovernorPolicy.totalRefill(share, usage);
        Map<Lane, Double> lanes = GovernorPolicy.laneRefill(total);

        assertThat(total).isGreaterThanOrEqualTo(0);
        assertThat(total * GovernorPolicy.HORIZON_SECONDS)
                .isLessThanOrEqualTo(Math.max(0, usage.max() * share / 100.0 - usage.used()) + 1e-6);
        assertThat(lanes.values()).allSatisfy(r -> assertThat(r).isGreaterThanOrEqualTo(0));
        assertThat(lanes.values().stream().mapToDouble(Double::doubleValue).sum()).isCloseTo(total,
                org.assertj.core.data.Offset.offset(1e-9));
        assertThat(lanes.get(Lane.LIVE)).isGreaterThanOrEqualTo(lanes.get(Lane.REPAIR));
        assertThat(lanes.get(Lane.REPAIR)).isGreaterThanOrEqualTo(lanes.get(Lane.BACKFILL));
    }

    @Property(tries = 1000, seed = "20261215")
    void aBucketNeverOverflowsOrShrinksOnRefill(@ForAll @DoubleRange(min = 0, max = 500) double tokens,
                                                @ForAll @DoubleRange(min = 0, max = 500) double capacity,
                                                @ForAll @DoubleRange(min = 0, max = 100) double perSecond,
                                                @ForAll @DoubleRange(min = -10, max = 1e6) double elapsed) {
        double t = Math.min(tokens, capacity);
        double after = GovernorPolicy.refill(t, capacity, perSecond, elapsed);

        assertThat(after).isBetween(t, capacity);
    }

    @Property(tries = 1000, seed = "20261215")
    void livePriorityHoldsInEveryState(@ForAll GovernorState state, @ForAll boolean pauseExpired) {
        for (Lane lane : List.of(Lane.REPAIR, Lane.BACKFILL)) {
            if (state.allows(lane, pauseExpired)) {
                assertThat(state.allows(Lane.LIVE, pauseExpired)).as("%s open while LIVE closed", lane).isTrue();
            }
        }
    }

    @Property(tries = 2000, seed = "20261215")
    void observationsFollowTheFloorsWithHysteresis(@ForAll GovernorState current,
                                                   @ForAll @DoubleRange(min = 0, max = 100) double remaining) {
        GovernorState next = POLICY.next(current, remaining);

        if (current == GovernorState.LIMIT_PAUSED) {
            assertThat(next).as("only a probe ends the limit pause").isEqualTo(GovernorState.LIMIT_PAUSED);
            return;
        }
        if (remaining < 5) {
            assertThat(next).isEqualTo(GovernorState.WRITES_PAUSED);
        } else if (remaining < 20) {
            assertThat(next).isEqualTo(GovernorState.LIVE_ONLY);
        } else if (remaining < 25) {
            assertThat(next).as("hysteresis band").isIn(current == GovernorState.NORMAL ? GovernorState.NORMAL
                    : GovernorState.LIVE_ONLY);
        } else {
            assertThat(next).isEqualTo(current == GovernorState.WRITES_PAUSED ? GovernorState.LIVE_ONLY
                    : GovernorState.NORMAL);
        }
        assertThat(next.allows(Lane.BACKFILL, false)).as("no backfill below 20%% of the share")
                .isEqualTo(next == GovernorState.NORMAL);
    }

    @Property(tries = 1000, seed = "20261215")
    void remainingShareIsAPercentage(@ForAll("usage") ApiUsage usage, @ForAll @IntRange(min = 1, max = 90) int share) {
        assertThat(GovernorPolicy.remainingPercent(share, usage)).isBetween(0.0, 100.0);
    }
}
