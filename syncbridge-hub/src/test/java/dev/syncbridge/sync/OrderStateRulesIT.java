package dev.syncbridge.sync;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.syncbridge.fixtures.AbstractInboxIT;
import dev.syncbridge.fixtures.Northwind;
import dev.syncbridge.messaging.api.InboxSource;
import dev.syncbridge.messaging.api.InboxStatus;
import dev.syncbridge.messaging.api.NewInboxEvent;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;

/** T-5.4: Opportunity changes after the order went to the ERP open cases and send nothing (BR-05, BR-06, BR-09). */
class OrderStateRulesIT extends AbstractInboxIT {

    private static final Instant T = Instant.parse("2026-12-12T09:00:00Z");
    private static final String OPP = Northwind.OPPORTUNITY_WORKED;

    private void sagaIn(String status) {
        jdbc.sql("""
                INSERT INTO saga.saga_instance (id, saga_type, business_key, status, pivot_passed, context,
                                                correlation_id, source_inbox_event_id)
                VALUES (:id, 'ORDER', :opp, :status, :pivot, '{}'::jsonb, :corr, 1)""")
                .param("id", UUID.randomUUID()).param("opp", OPP).param("status", status)
                .param("pivot", status.equals("COMPLETED")).param("corr", UUID.randomUUID()).update();
    }

    private long opportunityChange(String eventId, Instant at, String user, String origin, List<String> changed,
                                   String fields) {
        return storeRow(new NewInboxEvent(InboxSource.SF_CDC, eventId, "/data/OpportunityChangeEvent", null,
                "opportunity", OPP, "UPDATE", at, null, user, origin, changed, "OpportunityChangeEvent-v1", """
                {"ChangeEventHeader":{"entityName":"Opportunity","recordIds":["%s"],"changeType":"UPDATE",
                 "changedFields":%s}%s}""".formatted(OPP, changed.stream().map(f -> "\"" + f + "\"").toList(),
                fields), UUID.randomUUID(), InboxStatus.RECEIVED, null, null));
    }

    private long stageChange(String eventId, Instant at, String stage) {
        return opportunityChange(eventId, at, Northwind.USER_SUBMITTER, UI_ORIGIN, List.of("StageName"),
                ",\"StageName\":\"" + stage + "\"");
    }

    private List<Map<String, @Nullable Object>> cases(String type) {
        return jdbc.sql("""
                SELECT c.status, c.strategy_applied, c.sf_values::text AS sf, c.trigger_inbox_event_id
                  FROM sync.conflict_case c JOIN sync.sync_record r ON r.id = c.sync_record_id
                 WHERE r.entity = 'opportunity' AND r.sf_id = :opp AND c.case_type = :type""")
                .param("opp", OPP).param("type", type).query().listOfRows();
    }

    private long erpCommands() {
        return jdbc.sql("SELECT count(*) FROM messaging.outbox_event").query(Long.class).single();
    }

    @Test
    void stageMovedAfterClosedWonOpensOrderStateConflict() { // TS-007, BR-05
        sagaIn("COMPLETED");
        long first = stageChange("opp-stage-1", T, "Negotiation");
        long second = stageChange("opp-stage-2", T.plusSeconds(30), "Closed Lost");

        processor.start();
        await().until(() -> status(second).equals("PROCESSED"));

        assertThat(status(first)).isEqualTo("PROCESSED");
        assertThat(note(second)).contains("BR-05");
        // one open case per Opportunity, kept up to date with the latest stage
        assertThat(cases("ORDER_STATE_CONFLICT")).singleElement().satisfies(c -> {
            assertThat(c).containsEntry("status", "OPEN").containsEntry("strategy_applied", "BR-05")
                    .containsEntry("trigger_inbox_event_id", second);
            assertThat((String) c.get("sf")).contains("Closed Lost");
        });
        assertThat(erpCommands()).as("nothing is cancelled in the ERP in v1").isZero();
    }

    @Test
    void amountChangeAfterWinOpensOrderAmendmentUnsupported() { // TS-008, BR-06
        sagaIn("RUNNING");
        long change = opportunityChange("opp-amount-1", T, Northwind.USER_SUBMITTER, UI_ORIGIN, List.of("Amount"),
                ",\"Amount\":131250.50");

        processor.start();
        await().until(() -> status(change).equals("PROCESSED"));

        assertThat(cases("ORDER_AMENDMENT_UNSUPPORTED")).singleElement().satisfies(c -> {
            assertThat(c).containsEntry("status", "OPEN").containsEntry("strategy_applied", "BR-06");
            assertThat((String) c.get("sf")).contains("131250.50");
        });
        assertThat(cases("ORDER_STATE_CONFLICT")).isEmpty();
        assertThat(erpCommands()).as("amendments are not sent to the ERP in v1").isZero();
    }

    @Test
    void changesBeforeTheOrderIsLiveOrWrittenByTheHubOpenNothing() { // BR-05/BR-06 scope, FR-05
        long noSaga = stageChange("opp-early-1", T, "Negotiation");
        processor.start();
        await().until(() -> status(noSaga).equals("SKIPPED"));
        processor.stop();

        sagaIn("COMPENSATED"); // a rejected or compensated order is not in the ERP
        long compensated = stageChange("opp-early-2", T.plusSeconds(10), "Prospecting");
        long hubWrite = opportunityChange("opp-echo-1", T.plusSeconds(20), INTEGRATION_USER, HUB_ORIGIN,
                List.of("Amount"), ",\"Amount\":10.00");
        long other = opportunityChange("opp-other-1", T.plusSeconds(30), Northwind.USER_SUBMITTER, UI_ORIGIN,
                List.of("Description"), ",\"Description\":\"call back\"");
        processor.start();
        await().until(() -> !status(other).equals("RECEIVED"));

        assertThat(status(compensated)).isEqualTo("SKIPPED");
        assertThat(status(hubWrite)).isEqualTo("ECHO");
        assertThat(status(other)).isEqualTo("SKIPPED");
        assertThat(jdbc.sql("SELECT count(*) FROM sync.conflict_case").query(Long.class).single()).isZero();
    }

    @Test
    void accountDeleteMarksSfDeletedAndNothingIsDeletedInTheErp() { // TS-009, BR-09
        store(AccountEvent.rename("del-acc-1", Northwind.ACCOUNT_NORTHWIND, T, "Northwind Traders"));
        long delete = store(new AccountEvent("del-acc-2", Northwind.ACCOUNT_NORTHWIND, "DELETE", T.plusSeconds(5),
                Northwind.USER_SUBMITTER, UI_ORIGIN, null, null, null, List.of()));

        processor.start();
        await().until(() -> status(delete).equals("PROCESSED"));

        assertThat(jdbc.sql("SELECT status FROM sync.sync_record WHERE entity = 'account' AND sf_id = :k")
                .param("k", Northwind.ACCOUNT_NORTHWIND).query(String.class).single()).isEqualTo("SF_DELETED");
        assertThat(note(delete)).contains("BR-09");
        assertThat(erpCommands()).as("no ERP command for a delete").isZero();
    }
}
