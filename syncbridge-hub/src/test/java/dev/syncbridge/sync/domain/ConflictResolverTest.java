package dev.syncbridge.sync.domain;

import static org.assertj.core.api.Assertions.assertThat;

import dev.syncbridge.sync.domain.Resolution.Kind;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

class ConflictResolverTest {

    static final Instant T0 = Instant.parse("2026-12-15T10:00:00Z");
    static final FieldPolicy LWW = policy(Strategy.LAST_WRITER_WINS, null, Direction.BIDIRECTIONAL);
    static final Map<String, @Nullable String> OLD = address("1 Old Road");
    static final Map<String, @Nullable String> SF_NEW = address("2 Salesforce Street");
    static final Map<String, @Nullable String> ERP_NEW = address("3 Erp Avenue");

    // FR-12 AC1 (FC-20): the demo's double edit 600 ms apart opens a case and nothing is written to either side
    @Test
    void doubleEditWithinToleranceOpensACaseAndWithdrawsTheWrite() {
        GroupState agreed = agreedOn(OLD);
        Resolution first = ConflictResolver.resolve(LWW, agreed, change(Side.SALESFORCE, SF_NEW, T0), false);
        assertThat(first.kind()).isEqualTo(Kind.APPLIED);
        assertThat(first.write()).isNotNull();

        Resolution second = ConflictResolver.resolve(LWW, first.state(),
                change(Side.ERP, ERP_NEW, T0.plusMillis(600)), false);

        assertThat(second.kind()).isEqualTo(Kind.CONFLICT);
        assertThat(second.escalatedBy()).isEqualTo(Strategy.LAST_WRITER_WINS);
        assertThat(second.write()).isNull();
        assertThat(second.state().pending()).as("the SF → ERP write is withdrawn").isEmpty();
        assertThat(second.state().baseHash()).isEqualTo(GroupHash.of(OLD));
        assertThat(second.state().sf().values()).isEqualTo(SF_NEW);
        assertThat(second.state().erp().values()).isEqualTo(ERP_NEW);
    }

    // API-23: the operator's choice is the base before the losing side holds it; a later edit on the winning side
    // must reach the losing side, not reopen a conflict against the value the operator overruled
    @Test
    void afterAnOperatorChoiceTheWinningSideCanStillChangeTheValue() {
        GroupState conflicted = ConflictResolver.resolve(LWW, ConflictResolver.resolve(LWW, agreedOn(OLD),
                change(Side.SALESFORCE, SF_NEW, T0), false).state(),
                change(Side.ERP, ERP_NEW, T0.plusMillis(600)), false).state();
        GroupState chosen = conflicted.withoutPending().withBase(GroupHash.of(SF_NEW), SF_NEW)
                .withPending(new PendingWrite(Side.ERP, GroupHash.of(SF_NEW), SF_NEW));
        Map<String, @Nullable String> later = address("4 Later Lane");

        Resolution r = ConflictResolver.resolve(LWW, chosen, change(Side.SALESFORCE, later, T0.plusSeconds(60)),
                false);

        assertThat(r.kind()).isEqualTo(Kind.APPLIED);
        assertThat(r.write().target()).isEqualTo(Side.ERP);
        assertThat(r.write().values()).isEqualTo(later);
    }

    @Test
    void aChangeOnOneSideIsWrittenToTheOtherAndBecomesTheBaseOnceConfirmed() {
        Resolution r = ConflictResolver.resolve(LWW, agreedOn(OLD), change(Side.ERP, ERP_NEW, T0), false);

        assertThat(r.kind()).isEqualTo(Kind.APPLIED);
        assertThat(r.write().target()).isEqualTo(Side.SALESFORCE);
        assertThat(r.write().values()).isEqualTo(ERP_NEW);
        assertThat(r.state().baseHash()).as("base moves only on confirmation").isEqualTo(GroupHash.of(OLD));

        GroupState confirmed = r.state().confirm(Side.SALESFORCE, GroupHash.of(ERP_NEW));
        assertThat(confirmed.baseHash()).isEqualTo(GroupHash.of(ERP_NEW));
        assertThat(confirmed.base()).isEqualTo(ERP_NEW);
        assertThat(confirmed.pending()).isEmpty();
    }

    @Test
    void theEchoOfThePendingWriteConfirmsIt() {
        Resolution applied = ConflictResolver.resolve(LWW, agreedOn(OLD), change(Side.SALESFORCE, SF_NEW, T0), false);

        Resolution echo = ConflictResolver.resolve(LWW, applied.state(),
                change(Side.ERP, SF_NEW, T0.plusSeconds(1)), false);

        assertThat(echo.kind()).isEqualTo(Kind.CONFIRMED);
        assertThat(echo.write()).isNull();
        assertThat(echo.state().baseHash()).isEqualTo(GroupHash.of(SF_NEW));
    }

    @Test
    void outsideTheToleranceTheLaterChangeWinsEitherWay() {
        GroupState sfChanged = agreedOn(OLD).withSide(Side.SALESFORCE, side(SF_NEW, T0));

        Resolution erpLater = ConflictResolver.resolve(LWW, sfChanged,
                change(Side.ERP, ERP_NEW, T0.plusSeconds(3)), false);
        assertThat(erpLater.kind()).isEqualTo(Kind.INCOMING_WINS);
        assertThat(erpLater.write().target()).isEqualTo(Side.SALESFORCE);
        assertThat(erpLater.write().values()).isEqualTo(ERP_NEW);

        Resolution erpEarlier = ConflictResolver.resolve(LWW, sfChanged,
                change(Side.ERP, ERP_NEW, T0.minusSeconds(3)), false);
        assertThat(erpEarlier.kind()).isEqualTo(Kind.OTHER_WINS);
        assertThat(erpEarlier.write().target()).isEqualTo(Side.ERP);
        assertThat(erpEarlier.write().values()).isEqualTo(SF_NEW);
    }

    @Test
    void sourceOfTruthAlwaysKeepsTheOwnersValue() {
        FieldPolicy erpOwns = policy(Strategy.SOURCE_OF_TRUTH, Side.ERP, Direction.BIDIRECTIONAL);
        GroupState erpChanged = agreedOn(OLD).withSide(Side.ERP, side(ERP_NEW, T0));

        Resolution r = ConflictResolver.resolve(erpOwns, erpChanged,
                change(Side.SALESFORCE, SF_NEW, T0.plusSeconds(30)), false);

        assertThat(r.kind()).isEqualTo(Kind.OTHER_WINS);
        assertThat(r.write().target()).isEqualTo(Side.SALESFORCE);
        assertThat(r.write().values()).isEqualTo(ERP_NEW);
    }

    @Test
    void manualReviewNeverWritesWhenBothChanged() {
        FieldPolicy manual = policy(Strategy.MANUAL_REVIEW, null, Direction.BIDIRECTIONAL);
        GroupState erpChanged = agreedOn(OLD).withSide(Side.ERP, side(ERP_NEW, T0));

        Resolution r = ConflictResolver.resolve(manual, erpChanged, change(Side.SALESFORCE, SF_NEW, T0), false);

        assertThat(r.kind()).isEqualTo(Kind.CONFLICT);
        assertThat(r.escalatedBy()).isEqualTo(Strategy.MANUAL_REVIEW);
        assertThat(r.write()).isNull();
    }

    @Test
    void bothSidesChangingToTheSameValueConvergeWithoutAWrite() {
        GroupState erpChanged = agreedOn(OLD).withSide(Side.ERP, side(SF_NEW, T0));

        Resolution r = ConflictResolver.resolve(LWW, erpChanged, change(Side.SALESFORCE, SF_NEW, T0), true);

        assertThat(r.kind()).isEqualTo(Kind.CONVERGED);
        assertThat(r.supersedesCase()).isTrue();
        assertThat(r.write()).isNull();
        assertThat(r.state().baseHash()).isEqualTo(GroupHash.of(SF_NEW));
    }

    @Test
    void aOneWayPolicyRecordsChangesFromTheOtherSideWithoutWriting() {
        FieldPolicy sfToErp = policy(Strategy.SOURCE_OF_TRUTH, Side.SALESFORCE, Direction.SF_TO_ERP);

        Resolution r = ConflictResolver.resolve(sfToErp, agreedOn(OLD), change(Side.ERP, ERP_NEW, T0), false);

        assertThat(r.kind()).isEqualTo(Kind.RECORDED_ONLY);
        assertThat(r.write()).isNull();
        assertThat(r.state().erp().hash()).isEqualTo(GroupHash.of(ERP_NEW));
    }

    @Test
    void whileACaseIsOpenANewDifferingValueOnlyUpdatesTheCase() {
        GroupState conflicted = agreedOn(OLD).withSide(Side.SALESFORCE, side(SF_NEW, T0))
                .withSide(Side.ERP, side(ERP_NEW, T0));

        Resolution r = ConflictResolver.resolve(LWW, conflicted,
                change(Side.SALESFORCE, address("4 Later Lane"), T0.plusSeconds(30)), true);

        assertThat(r.kind()).isEqualTo(Kind.CONFLICT);
        assertThat(r.write()).isNull();
    }

    @Test
    void aRevertBeforeConfirmationReplacesThePendingWrite() {
        Resolution applied = ConflictResolver.resolve(LWW, agreedOn(OLD), change(Side.SALESFORCE, SF_NEW, T0), false);

        Resolution revert = ConflictResolver.resolve(LWW, applied.state(),
                change(Side.SALESFORCE, OLD, T0.plusSeconds(1)), false);

        assertThat(revert.kind()).isEqualTo(Kind.APPLIED);
        assertThat(revert.write().values()).isEqualTo(OLD);
        assertThat(revert.state().pendingTo(Side.ERP).hash()).isEqualTo(GroupHash.of(OLD));
    }

    @Test
    void aMissingTimestampGoesToReviewRatherThanGuessing() {
        GroupState erpChanged = agreedOn(OLD).withSide(Side.ERP, side(ERP_NEW, null));

        Resolution r = ConflictResolver.resolve(LWW, erpChanged, change(Side.SALESFORCE, SF_NEW, T0), false);

        assertThat(r.kind()).isEqualTo(Kind.CONFLICT);
    }

    @Test
    void theWinnersUnknownValuesAreNeverGuessed() {
        GroupState erpChangedHashOnly = agreedOn(OLD).withSide(Side.ERP,
                new SideState(GroupHash.of(ERP_NEW), T0.toString(), "7"));

        Resolution r = ConflictResolver.resolve(LWW, erpChangedHashOnly,
                change(Side.SALESFORCE, SF_NEW, T0.minusSeconds(10)), false);

        assertThat(r.kind()).as("ERP wins but its values are unknown").isEqualTo(Kind.CONFLICT);
    }

    // FC-50: the ERP changed at ERP_AT, the hub wrote that value to Salesforce (accepted at WRITTEN_AT), and a user's
    // Salesforce edit committed before the hub's write is only seen afterwards: Salesforce no longer holds it
    static final Instant ERP_AT = T0;

    static GroupState afterHubWroteErpValue(Instant writtenAt) {
        Resolution erp = ConflictResolver.resolve(LWW, agreedOn(OLD), change(Side.ERP, ERP_NEW, ERP_AT), false);
        assertThat(erp.kind()).isEqualTo(Kind.APPLIED);
        return erp.state().confirmHubWrite(Side.SALESFORCE, GroupHash.of(ERP_NEW), writtenAt);
    }

    @Test
    void anEditTheHubsWriteOverwroteWithinToleranceOpensACase() { // FC-50, UC-09
        GroupState s = afterHubWroteErpValue(ERP_AT.plusMillis(1300));

        Resolution r = ConflictResolver.resolve(LWW, s, change(Side.SALESFORCE, SF_NEW, ERP_AT.plusMillis(400)),
                false);

        assertThat(r.kind()).isEqualTo(Kind.CONFLICT);
        assertThat(r.write()).isNull();
        assertThat(r.state().sf().values()).as("the case shows the user's value").isEqualTo(SF_NEW);
        assertThat(r.state().sf().isOverwritten()).as("Salesforce no longer holds it").isTrue();
        assertThat(r.state().erp().values()).isEqualTo(ERP_NEW);
        assertThat(r.reason()).contains("overwritten by the hub's write");
    }

    @Test
    void theHubsOwnWriteArrivingAfterwardsLeavesTheCaseOpen() { // FC-50: the echo is not Salesforce agreeing
        GroupState conflicted = ConflictResolver.resolve(LWW, afterHubWroteErpValue(ERP_AT.plusMillis(1300)),
                change(Side.SALESFORCE, SF_NEW, ERP_AT.plusMillis(400)), false).state();

        Resolution echo = ConflictResolver.resolve(LWW, conflicted,
                change(Side.SALESFORCE, ERP_NEW, ERP_AT.plusMillis(1000)), true);

        assertThat(echo.kind()).isEqualTo(Kind.NO_CHANGE);
        assertThat(echo.supersedesCase()).isFalse();
        assertThat(echo.state().sf().values()).isEqualTo(SF_NEW);
    }

    @Test
    void anOverwrittenEditClearlyLaterThanTheErpChangeWinsOnBothSides() { // FC-50, last writer wins
        GroupState s = afterHubWroteErpValue(ERP_AT.plusSeconds(6));

        Resolution r = ConflictResolver.resolve(LWW, s, change(Side.SALESFORCE, SF_NEW, ERP_AT.plusSeconds(4)),
                false);

        assertThat(r.kind()).isEqualTo(Kind.INCOMING_WINS);
        assertThat(r.write().target()).as("Salesforce holds the ERP value now").isEqualTo(Side.SALESFORCE);
        assertThat(r.write().values()).isEqualTo(SF_NEW);
        assertThat(r.state().pendingTo(Side.ERP).values()).isEqualTo(SF_NEW);
    }

    @Test
    void anOverwrittenEditClearlyEarlierThanTheErpChangeIsSuperseded() { // FC-50: the later ERP change won rightly
        GroupState s = afterHubWroteErpValue(ERP_AT.plusSeconds(6));

        Resolution r = ConflictResolver.resolve(LWW, s, change(Side.SALESFORCE, SF_NEW, ERP_AT.minusSeconds(5)),
                false);

        assertThat(r.kind()).isEqualTo(Kind.NO_CHANGE);
        assertThat(r.write()).isNull();
        assertThat(r.state().sf().hash()).as("Salesforce still holds the ERP value").isEqualTo(GroupHash.of(ERP_NEW));
        assertThat(r.reason()).contains("later ERP change");
    }

    @Test
    void anEditAfterTheHubsWriteIsAnOrdinaryChange() { // FC-50 must not touch the normal path
        GroupState s = afterHubWroteErpValue(ERP_AT.plusMillis(1300));

        Resolution r = ConflictResolver.resolve(LWW, s, change(Side.SALESFORCE, SF_NEW, ERP_AT.plusSeconds(30)),
                false);

        assertThat(r.kind()).isEqualTo(Kind.APPLIED);
        assertThat(r.write().target()).isEqualTo(Side.ERP);
    }

    static FieldPolicy policy(Strategy strategy, @Nullable Side source, Direction direction) {
        return new FieldPolicy("account", "shipping_address",
                List.of("street", "city", "state", "postal_code", "country"), strategy, source, direction,
                Duration.ofMillis(2000), true, 0);
    }

    static Map<String, @Nullable String> address(String street) {
        Map<String, @Nullable String> m = new LinkedHashMap<>();
        m.put("street", street);
        m.put("city", "Pune");
        m.put("state", "MH");
        m.put("postal_code", "411001");
        m.put("country", "IN");
        return m;
    }

    static GroupState agreedOn(Map<String, @Nullable String> values) {
        String h = GroupHash.of(values);
        return GroupState.empty().withSide(Side.SALESFORCE, new SideState(h, T0.minusSeconds(60).toString(), "1",
                        values))
                .withSide(Side.ERP, new SideState(h, T0.minusSeconds(60).toString(), "1", values))
                .withBase(h, values);
    }

    static SideState side(Map<String, @Nullable String> values, @Nullable Instant ts) {
        return new SideState(GroupHash.of(values), ts == null ? null : ts.toString(), "2", values);
    }

    static GroupChange change(Side from, Map<String, @Nullable String> values, Instant ts) {
        return GroupChange.of(from, values, ts, null);
    }
}
