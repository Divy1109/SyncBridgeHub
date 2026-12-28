package dev.syncbridge.sync.domain;

import static org.assertj.core.api.Assertions.assertThat;

import dev.syncbridge.sync.domain.Resolution.Kind;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.constraints.IntRange;
import org.jspecify.annotations.Nullable;

/** FC-31: clock skew between the systems decides between a winner and review (fixed seed; jqwik prints it). */
class ConflictSkewProperty {

    static final Instant T0 = Instant.parse("2026-12-15T10:00:00Z");

    // TS-131 (FC-31): ERP timestamps shifted by up to ±15 s against Salesforce; outside the tolerance the later
    // change wins and is written to the other side, inside it (equal included) the case goes to review
    @Property(tries = 1000, seed = "20261216")
    void toleranceDecidesBetweenWinAndReview(@ForAll @IntRange(min = 0, max = 10_000) int toleranceMs,
                                             @ForAll @IntRange(min = -15_000, max = 15_000) int skewMs,
                                             @ForAll boolean salesforceArrivesFirst) {
        FieldPolicy policy = new FieldPolicy("account", "shipping_address", List.of("street"),
                Strategy.LAST_WRITER_WINS, null, Direction.BIDIRECTIONAL, Duration.ofMillis(toleranceMs), true, 0);
        Map<String, @Nullable String> base = Map.of("street", "1 Old Road");
        Map<String, @Nullable String> sfValue = Map.of("street", "2 Salesforce Street");
        Map<String, @Nullable String> erpValue = Map.of("street", "3 Erp Avenue");
        Instant sfTs = T0;
        Instant erpTs = T0.plusMillis(skewMs);
        GroupChange sf = GroupChange.of(Side.SALESFORCE, sfValue, sfTs, null);
        GroupChange erp = GroupChange.of(Side.ERP, erpValue, erpTs, "2");
        GroupChange first = salesforceArrivesFirst ? sf : erp;
        GroupChange second = salesforceArrivesFirst ? erp : sf;

        GroupState agreed = GroupState.empty().withBase(GroupHash.of(base), base)
                .withSide(Side.SALESFORCE, new SideState(GroupHash.of(base), T0.minusSeconds(60).toString(), "1", base))
                .withSide(Side.ERP, new SideState(GroupHash.of(base), T0.minusSeconds(60).toString(), "1", base));
        Resolution afterFirst = ConflictResolver.resolve(policy, agreed, first, false);
        Resolution r = ConflictResolver.resolve(policy, afterFirst.state(), second, false);

        if (Math.abs(skewMs) <= toleranceMs) {
            assertThat(r.kind()).isEqualTo(Kind.CONFLICT);
            assertThat(r.write()).isNull();
            assertThat(r.state().pending()).isEmpty();
        } else {
            GroupChange later = erpTs.isAfter(sfTs) ? erp : sf;
            assertThat(r.kind()).isIn(Kind.INCOMING_WINS, Kind.OTHER_WINS);
            assertThat(r.write().hash()).isEqualTo(later.hash());
            assertThat(r.write().target()).isEqualTo(later.from().other());
            assertThat(r.state().pending()).containsOnlyKeys(later.from().other());
        }
    }
}
