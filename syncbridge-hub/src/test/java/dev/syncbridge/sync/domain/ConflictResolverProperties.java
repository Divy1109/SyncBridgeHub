package dev.syncbridge.sync.domain;

import static org.assertj.core.api.Assertions.assertThat;

import dev.syncbridge.sync.domain.Resolution.Kind;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import net.jqwik.api.Arbitraries;
import net.jqwik.api.Arbitrary;
import net.jqwik.api.Combinators;
import net.jqwik.api.ForAll;
import net.jqwik.api.Property;
import net.jqwik.api.Provide;
import net.jqwik.api.Tuple;
import net.jqwik.api.statistics.Statistics;
import org.jspecify.annotations.Nullable;

/**
 * ADR-0012 invariants of the three-way resolver over generated states (FR-12, FR-13). Values come from a pool of
 * four so that equal values, reverts and convergence are generated often (fixed seed; jqwik prints it on failure).
 */
class ConflictResolverProperties {

    static final Instant T0 = Instant.parse("2026-12-15T10:00:00Z");
    static final List<Map<String, @Nullable String>> POOL = List.of(Map.of("street", "A"), Map.of("street", "B"),
            Map.of("street", "C"), Map.of("street", "D"));
    static final Set<Kind> WRITES = EnumSet.of(Kind.APPLIED, Kind.INCOMING_WINS, Kind.OTHER_WINS);

    record Case(FieldPolicy policy, GroupState state, GroupChange change, boolean caseOpen) {
    }

    @Provide
    Arbitrary<Case> cases() {
        Arbitrary<FieldPolicy> policies = Combinators.combine(Arbitraries.of(Strategy.class),
                Arbitraries.of(Side.class), Arbitraries.frequency(Tuple.of(6, Direction.BIDIRECTIONAL),
                        Tuple.of(1, Direction.SF_TO_ERP), Tuple.of(1, Direction.ERP_TO_SF)),
                Arbitraries.integers().between(0, 5_000), Arbitraries.of(true, true, true, false))
                .as((strategy, owner, direction, tol, enabled) -> new FieldPolicy("account", "g", List.of("street"),
                        strategy, strategy == Strategy.SOURCE_OF_TRUTH ? owner : null, direction,
                        Duration.ofMillis(tol), enabled, 0));
        Arbitrary<Optional<SideState>> sides = Combinators.combine(Arbitraries.integers().between(0, 3),
                Arbitraries.integers().between(-8_000, 8_000), Arbitraries.of(true, true, false))
                .as((v, ms, knownValues) -> new SideState(GroupHash.of(POOL.get(v)), T0.plusMillis(ms).toString(),
                        "1", knownValues ? POOL.get(v) : null))
                .optional(0.9);
        Arbitrary<Optional<Integer>> base = Arbitraries.integers().between(0, 3).optional(0.9);
        Arbitrary<Optional<PendingWrite>> pending = Combinators.combine(Arbitraries.of(Side.class),
                Arbitraries.integers().between(0, 3))
                .as((side, v) -> new PendingWrite(side, GroupHash.of(POOL.get(v)), POOL.get(v))).optional(0.3);
        Arbitrary<GroupState> states = Combinators.combine(base, sides, sides, pending).as((b, sf, erp, p) -> {
            GroupState s = new GroupState(b.map(i -> GroupHash.of(POOL.get(i))).orElse(null), sf.orElse(null),
                    erp.orElse(null), b.map(POOL::get).orElse(null), null);
            return p.map(s::withPending).orElse(s);
        });
        Arbitrary<GroupChange> changes = Combinators.combine(Arbitraries.of(Side.class),
                Arbitraries.integers().between(0, 3), Arbitraries.integers().between(-8_000, 8_000))
                .as((from, v, ms) -> GroupChange.of(from, POOL.get(v), T0.plusMillis(ms), "2"));
        return Combinators.combine(policies, states, changes, Arbitraries.of(true, false, false, false))
                .as(Case::new);
    }

    // FR-12 AC3: no incoming value is lost without a case: it is recorded as that side's state, and only the
    // three writing outcomes write, always to one side with a value one of the sides holds
    @Property(tries = 1000, seed = "20261216")
    void everyIncomingValueIsRecordedAndOnlyDecidedOutcomesWrite(@ForAll("cases") Case c) {
        Resolution r = ConflictResolver.resolve(c.policy(), c.state(), c.change(), c.caseOpen());
        Statistics.label("outcome").collect(r.kind());
        Statistics.label("outcome").coverage(check -> {
            for (Kind k : Kind.values()) {
                check.check(k).percentage((java.util.function.Predicate<Double>) p -> p > 1.0);
            }
        });

        assertThat(r.state().side(c.change().from()).hash()).isEqualTo(c.change().hash());
        if (WRITES.contains(r.kind())) {
            PendingWrite w = r.write();
            assertThat(w).isNotNull();
            assertThat(r.state().pendingTo(w.target())).isEqualTo(w);
            assertThat(w.hash()).as("a value one of the sides holds").isIn(
                    java.util.stream.Stream.of(r.state().sf(), r.state().erp()).filter(java.util.Objects::nonNull)
                            .map(SideState::hash).toList());
            assertThat(c.caseOpen()).as("no write while a case is open").isFalse();
        } else {
            assertThat(r.write()).isNull();
        }
        if (r.kind() == Kind.CONFLICT) {
            assertThat(r.state().pending()).as("nothing is written while a case decides").isEmpty();
        }
    }

    // ADR-0012: a value seen on one side only is written to the other, unless the policy forbids that direction
    @Property(tries = 1000, seed = "20261216")
    void aChangeOnOnlyOneSidePropagatesWhenTheDirectionAllows(@ForAll("cases") Case c) {
        GroupState s = c.state().withoutPending();
        Side to = c.change().from().other();
        SideState other = s.side(to);
        boolean otherUnchanged = other == null || other.hash().equals(s.baseHash());
        boolean fresh = !c.change().hash().equals(s.baseHash()) && (s.side(c.change().from()) == null
                || !s.side(c.change().from()).hash().equals(c.change().hash()));
        if (!otherUnchanged || !fresh || c.caseOpen()) {
            return;
        }
        Resolution r = ConflictResolver.resolve(c.policy(), s, c.change(), false);

        if (c.policy().enabled() && c.policy().direction().allows(c.change().from())) {
            assertThat(r.kind()).isEqualTo(Kind.APPLIED);
            assertThat(r.write().target()).isEqualTo(to);
            assertThat(r.write().hash()).isEqualTo(c.change().hash());
        } else {
            assertThat(r.kind()).isEqualTo(Kind.RECORDED_ONLY);
        }
    }

    // ADR-0012: when both changed differently under SOURCE_OF_TRUTH, the owner's value is what gets written
    @Property(tries = 1000, seed = "20261216")
    void theSourceOfTruthsValueIsTheOnlyOneEverWritten(@ForAll("cases") Case c) {
        if (c.policy().strategy() != Strategy.SOURCE_OF_TRUTH) {
            return;
        }
        Resolution r = ConflictResolver.resolve(c.policy(), c.state(), c.change(), c.caseOpen());

        if (r.kind() == Kind.INCOMING_WINS || r.kind() == Kind.OTHER_WINS) {
            Side owner = c.policy().sourceOfTruth();
            assertThat(r.write().target()).isEqualTo(owner.other());
            assertThat(r.write().hash()).isEqualTo(r.state().side(owner).hash());
        }
    }

    // Swapping Salesforce and ERP (policy owner and direction included) gives the mirrored decision
    @Property(tries = 1000, seed = "20261216")
    void theDecisionDoesNotDependOnWhichSideIsWhich(@ForAll("cases") Case c) {
        Resolution r = ConflictResolver.resolve(c.policy(), c.state(), c.change(), c.caseOpen());
        Resolution m = ConflictResolver.resolve(mirror(c.policy()), mirror(c.state()), mirror(c.change()),
                c.caseOpen());

        assertThat(m.kind()).isEqualTo(r.kind());
        assertThat(m.state()).isEqualTo(mirror(r.state()));
        if (r.write() != null) {
            assertThat(m.write().target()).isEqualTo(r.write().target().other());
            assertThat(m.write().hash()).isEqualTo(r.write().hash());
        }
    }

    // Once every write a decision made is confirmed, both sides hold the same value and it is the base
    @Property(tries = 1000, seed = "20261216")
    void confirmingTheWriteLeavesBothSidesAgreedOnTheBase(@ForAll("cases") Case c) {
        Resolution r = ConflictResolver.resolve(c.policy(), c.state(), c.change(), c.caseOpen());
        if (r.write() == null || !r.state().pending().keySet().equals(Set.of(r.write().target()))) {
            return;
        }
        GroupState s = r.state().confirm(r.write().target(), r.write().hash());

        assertThat(s.pending()).isEmpty();
        assertThat(s.sf().hash()).isEqualTo(s.erp().hash());
        assertThat(s.baseHash()).isEqualTo(s.sf().hash());
    }

    static FieldPolicy mirror(FieldPolicy p) {
        Direction d = switch (p.direction()) {
            case BIDIRECTIONAL -> Direction.BIDIRECTIONAL;
            case SF_TO_ERP -> Direction.ERP_TO_SF;
            case ERP_TO_SF -> Direction.SF_TO_ERP;
        };
        return new FieldPolicy(p.entity(), p.fieldGroup(), p.fields(), p.strategy(),
                p.sourceOfTruth() == null ? null : p.sourceOfTruth().other(), d, p.skewTolerance(), p.enabled(),
                p.version());
    }

    static GroupState mirror(GroupState s) {
        GroupState m = new GroupState(s.baseHash(), s.erp(), s.sf(), s.base(), null);
        for (PendingWrite w : s.pending().values()) {
            m = m.withPending(new PendingWrite(w.target().other(), w.hash(), w.values()));
        }
        return m;
    }

    static GroupChange mirror(GroupChange c) {
        return new GroupChange(c.from().other(), c.values(), c.hash(), c.sourceTs(), c.sourceVersion());
    }
}
