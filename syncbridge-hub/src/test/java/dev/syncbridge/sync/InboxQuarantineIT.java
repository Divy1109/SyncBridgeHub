package dev.syncbridge.sync;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.syncbridge.fixtures.AbstractInboxIT;
import dev.syncbridge.fixtures.Northwind;
import dev.syncbridge.messaging.api.InboxClaimer;
import dev.syncbridge.messaging.api.InboxSource;
import dev.syncbridge.messaging.api.InboxStatus;
import dev.syncbridge.messaging.api.NewInboxEvent;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** docs/13 §3.3 inbox failures: retries, quarantine blocking only its own key, API-09 retry and skip. */
class InboxQuarantineIT extends AbstractInboxIT {

    private static final Instant T = Instant.parse("2026-12-12T09:00:00Z");

    @Autowired
    InboxClaimer claimer;

    /**
     * A snapshot that names another Opportunity than its event: unusable, so quarantined. (A readable snapshot that
     * only breaks BR-02, such as an unmapped product, starts its saga instead and is reported to Salesforce: TS-002.)
     */
    private long storeOrderNamingAnotherOpportunity() {
        String snapshot = Northwind.WORKED_SNAPSHOT_JSON.replaceFirst("\"id\":\"006J000000NwTrAIAV\"",
                "\"id\":\"006J000000ZzZzZIAV\"");
        String payload = """
                {"Opportunity_Id__c":"%s","Correlation_Id__c":"0193b7e2-5a10-7c3e-9d41-6f2a8b1c0e01",
                 "Schema_Version__c":1.0,"Snapshot_Json__c":%s}""".formatted(Northwind.OPPORTUNITY_WORKED,
                jdbc.sql("SELECT to_json(CAST(:s AS text))::text").param("s", snapshot).query(String.class).single());
        return storeRow(new NewInboxEvent(InboxSource.SF_PLATFORM_EVENT, "pe-mismatch", "/event/SB_Order_Submitted__e",
                null, "opportunity", Northwind.OPPORTUNITY_WORKED, "ORDER_SUBMITTED", T, null,
                Northwind.USER_SUBMITTER, null, List.of(), "SB_Order_Submitted__e-v1", payload,
                UUID.fromString("0193b7e2-5a10-7c3e-9d41-6f2a8b1c0e01"), InboxStatus.RECEIVED, null, null));
    }

    private long storeOpportunityChange(String eventId) {
        return storeRow(new NewInboxEvent(InboxSource.SF_CDC, eventId, "/data/OpportunityChangeEvent", null,
                "opportunity", Northwind.OPPORTUNITY_WORKED, "UPDATE", T.plusSeconds(5), null,
                Northwind.USER_SUBMITTER, UI_ORIGIN, List.of("StageName"), "OpportunityChangeEvent-v1", """
                {"ChangeEventHeader":{"entityName":"Opportunity","recordIds":["006J000000NwTrAIAV"],
                 "changeType":"UPDATE","changedFields":["StageName"]},"StageName":"Negotiation"}""",
                UUID.randomUUID(), InboxStatus.RECEIVED, null, null));
    }

    @Test
    void invalidEventIsQuarantinedWithAReasonAndBlocksOnlyItsOwnKey() { // TS-023, FR-06
        long poison = storeOrderNamingAnotherOpportunity();
        long sameKeyLater = storeOpportunityChange("opp-cdc-1");
        long otherKey = store(AccountEvent.rename("acc-1", Northwind.ACCOUNT_NORTHWIND, T, "Northwind Traders"));

        processor.start();

        await().until(() -> status(poison).equals("QUARANTINED") && status(otherKey).equals("PROCESSED"));
        Map<String, Object> row = jdbc.sql("""
                SELECT last_error_code, attempts, outcome_note FROM messaging.inbox_event WHERE id = :id""")
                .param("id", poison).query().singleRow();
        assertThat(row).containsEntry("last_error_code", "VALIDATION_FAILED").containsEntry("attempts", 1);
        assertThat((String) row.get("outcome_note")).contains("opportunity.id");
        assertThat(jdbc.sql("""
                SELECT error_class FROM messaging.message_failure WHERE source_kind = 'INBOX_EVENT' AND source_ref = :r""")
                .param("r", Long.toString(poison)).query(String.class).single()).isEqualTo("PERMANENT");
        await().during(Duration.ofMillis(300)).atMost(Duration.ofSeconds(2))
                .until(() -> status(sameKeyLater).equals("RECEIVED"));

        assertThat(claimer.skipQuarantined(poison, "operator: superseded by a corrected order event")).isTrue();

        await().until(() -> status(sameKeyLater).equals("SKIPPED"));
        assertThat(status(poison)).isEqualTo("SKIPPED");
    }

    @Test
    void retryableFailuresQuarantineAfterFiveAttemptsAndApiRetryProcessesInOrder() throws Exception { // TS-023, FR-06
        long first = store(AccountEvent.rename("q-1", Northwind.ACCOUNT_NORTHWIND, T, "Northwind Traders"));
        processor.start();
        await().until(() -> status(first).equals("PROCESSED"));
        processor.stop();

        try (Connection holder = migratorConnection()) {
            holder.setAutoCommit(false);
            try (Statement st = holder.createStatement()) { // another transaction holds the sync record (lock level 4)
                st.execute("SELECT id FROM sync.sync_record WHERE sf_id = '" + Northwind.ACCOUNT_NORTHWIND
                        + "' FOR UPDATE");
            }
            long blocked = store(AccountEvent.rename("q-2", Northwind.ACCOUNT_NORTHWIND, T.plusSeconds(1), "Renamed"));
            long after = store(AccountEvent.rename("q-3", Northwind.ACCOUNT_NORTHWIND, T.plusSeconds(2), "Renamed again"));
            long otherKey = store(AccountEvent.rename("q-4", Northwind.ACCOUNT_CONTOSO, T, "Contoso"));
            processor.start();

            await().atMost(Duration.ofSeconds(40)).until(() -> status(blocked).equals("QUARANTINED"));
            assertThat(jdbc.sql("SELECT attempts FROM messaging.inbox_event WHERE id = :id").param("id", blocked)
                    .query(Integer.class).single()).isEqualTo(5);
            assertThat(jdbc.sql("""
                    SELECT count(*) FROM messaging.message_failure
                     WHERE source_ref = :r AND error_code = 'DB_LOCK_TIMEOUT' AND error_class = 'RETRYABLE'""")
                    .param("r", Long.toString(blocked)).query(Long.class).single()).isEqualTo(5);
            assertThat(status(otherKey)).isEqualTo("PROCESSED");
            assertThat(status(after)).isEqualTo("RECEIVED");
            holder.rollback(); // the cause is fixed

            assertThat(claimer.retryQuarantined(blocked)).isTrue(); // API-09 retry

            await().until(() -> status(after).equals("PROCESSED"));
            assertThat(status(blocked)).isEqualTo("PROCESSED");
            assertThat(jdbc.sql("SELECT processed_at < (SELECT processed_at FROM messaging.inbox_event WHERE id = :a) "
                    + "FROM messaging.inbox_event WHERE id = :b").param("a", after).param("b", blocked)
                    .query(Boolean.class).single()).isTrue();
        }
    }
}
