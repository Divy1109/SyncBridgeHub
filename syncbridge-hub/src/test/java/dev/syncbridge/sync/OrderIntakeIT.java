package dev.syncbridge.sync;

import static org.assertj.core.api.Assertions.assertThat;

import dev.syncbridge.fixtures.AbstractOrderIT;
import dev.syncbridge.fixtures.Northwind;
import org.junit.jupiter.api.Test;

class OrderIntakeIT extends AbstractOrderIT {

    @Test
    void twoOrderEventsForOneOpportunityStartOneSaga() { // TS-108, FC-08, FR-16, BR-01
        long first = storeOrderEvent("pe-first", Northwind.WORKED_SNAPSHOT_JSON);
        long second = storeOrderEvent("pe-second", Northwind.WORKED_SNAPSHOT_JSON);

        processor.pollOnce("test-inbox");
        processor.pollOnce("test-inbox");

        assertThat(inboxStatus(first)).isEqualTo("PROCESSED");
        assertThat(inboxStatus(second)).isEqualTo("DUPLICATE_BUSINESS_KEY");
        assertThat(jdbc.sql("SELECT outcome_note FROM messaging.inbox_event WHERE id = :id").param("id", second)
                .query(String.class).single()).contains(Northwind.OPPORTUNITY_WORKED);
        assertThat(jdbc.sql("SELECT count(*) FROM saga.saga_instance").query(Long.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("""
                SELECT message_type FROM messaging.outbox_event""").query(String.class).list())
                .as("one EnsureCustomer, from the first event only").containsExactly("EnsureCustomer");
        assertThat(jdbc.sql("SELECT source_inbox_event_id FROM saga.saga_instance").query(Long.class).single())
                .isEqualTo(first);
    }
}
