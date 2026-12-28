package dev.syncbridge.ingest;

import static dev.syncbridge.fixtures.FakePubSub.ACCOUNT_CHANNEL;
import static dev.syncbridge.fixtures.FakePubSub.OPPORTUNITY_CHANNEL;
import static dev.syncbridge.fixtures.FakePubSub.ORDER_CHANNEL;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.syncbridge.fixtures.AbstractListenerIT;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** WF-01 receipt into the inbox (TX-01) and FC-07 duplicate deliveries. */
class InboxDedupIT extends AbstractListenerIT {

    @Test
    void sameEventIdTwiceIsStoredOnce() { // TS-107, FC-07, INV-02
        fake.duplicateDeliveries(true);

        listener.start();

        await().until(() -> checkpointReplay(ACCOUNT_CHANNEL) == 2004 && checkpointReplay(ORDER_CHANNEL) == 1002
                && checkpointReplay(OPPORTUNITY_CHANNEL) == 3002);
        // 2 orders + 4 account events (one names two records) + 2 opportunity events = 9 rows
        assertThat(inboxCount(ORDER_CHANNEL) + inboxCount(ACCOUNT_CHANNEL) + inboxCount(OPPORTUNITY_CHANNEL))
                .isEqualTo(9);
        assertThat(duplicateCount()).isEqualTo(9);
        assertThat(jdbc.sql("""
                SELECT count(*) FROM (SELECT source, event_id FROM messaging.inbox_event
                                       GROUP BY source, event_id HAVING count(*) > 1) d""")
                .query(Long.class).single()).isZero();
    }

    @Test
    void cdcEventNamingTwoRecordsIsExplodedAndOrderEventKeepsItsCorrelationId() { // docs/12 §2.3, WF-01 steps 2-3
        listener.start();

        await().until(() -> inboxCount(ACCOUNT_CHANNEL) == 5 && inboxCount(ORDER_CHANNEL) == 2);
        List<String> exploded = jdbc.sql("""
                SELECT event_id FROM messaging.inbox_event WHERE event_id LIKE '%:%' ORDER BY id""")
                .query(String.class).list();
        assertThat(exploded).containsExactly("5b7e8c90-1a2b-4c3d-8e9f-000000002003:001J000000NwUaAIAQ",
                "5b7e8c90-1a2b-4c3d-8e9f-000000002003:001J000000NwUbAIAQ");
        Map<String, Object> order = jdbc.sql("""
                SELECT source, entity, entity_id, event_type, correlation_id::text AS corr, status
                  FROM messaging.inbox_event WHERE event_id = '9f1c2a7e-0b5d-4e57-8a61-2c3d4e5f6a01'""")
                .query().singleRow();
        assertThat(order).containsEntry("source", "SF_PLATFORM_EVENT").containsEntry("entity", "opportunity")
                .containsEntry("entity_id", "006J000000NwTrAIAV").containsEntry("event_type", "ORDER_SUBMITTED")
                .containsEntry("corr", "0193b7e2-5a10-7c3e-9d41-6f2a8b1c0e01").containsEntry("status", "RECEIVED");
        assertThat(jdbc.sql("SELECT event_type FROM messaging.inbox_event WHERE entity_id = '001J000000NwUcAIAQ'")
                .query(String.class).single()).isEqualTo("DELETE");
    }

    @Test
    void undecodableEventIsQuarantinedOnItsOwnKeyAndTheStreamContinues() { // docs/13 §3.1 POISON
        fake.publishGarbage(ACCOUNT_CHANNEL, 2005, "5b7e8c90-1a2b-4c3d-8e9f-000000002005");
        fake.publish(ACCOUNT_CHANNEL, 2006, "5b7e8c90-1a2b-4c3d-8e9f-000000002006", """
                {"ChangeEventHeader":{"entityName":"Account","recordIds":["001J000000NwTrAIAQ"],"changeType":"UPDATE",
                 "changeOrigin":"com/salesforce/api/soap/66.0;client=SalesforceUI","transactionKey":"t-6",
                 "sequenceNumber":1,"commitTimestamp":1765540000000,"commitNumber":11000006,
                 "commitUser":"005J0000004AbCdIAK","nulledFields":[],"diffFields":[],"changedFields":["Name"]},
                 "Name":"Northwind Traders Ltd"}""");

        listener.start();

        await().until(() -> checkpointReplay(ACCOUNT_CHANNEL) == 2006);
        Map<String, Object> poison = jdbc.sql("""
                SELECT entity_id, status, last_error_code FROM messaging.inbox_event
                 WHERE event_id = '5b7e8c90-1a2b-4c3d-8e9f-000000002005'""").query().singleRow();
        assertThat(poison).containsEntry("entity_id", "poison:5b7e8c90-1a2b-4c3d-8e9f-000000002005")
                .containsEntry("status", "QUARANTINED").containsEntry("last_error_code", "DESERIALIZATION_FAILED");
    }
}
