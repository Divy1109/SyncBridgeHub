package dev.syncbridge.sync;

import static com.github.tomakehurst.wiremock.client.WireMock.patchRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.Test;

/** FC-09: out-of-order ERP events never move Salesforce backwards (FR-10, BR-10, UC-16). */
class ErpEventOrderingIT extends AbstractErpEventIT {

    @Test
    void olderVersionAfterNewerIsStale() { // TS-109, FC-09
        // version 3's original was lost on the way; version 4 arrives, then ERPADM-06 redelivers version 3
        UUID shipped = orderStatus("SHIPPED", 4, T.plusSeconds(10));
        UUID picking = UUID.randomUUID();
        publishOrderStatus(picking, 1, "PICKING", 3, T);
        intakeAll(2);

        pumpEventsUntil(this::writerIdle);

        assertThat(erpInboxStatus(shipped)).isEqualTo("PROCESSED");
        assertThat(erpInboxStatus(picking)).isEqualTo("STALE");
        assertThat(sf.findAll(patchRequestedFor(urlEqualTo(COMPOSITE)))).as("one write, never PICKING").hasSize(1);
        assertThat(lastStatusWritten()).isEqualTo("SHIPPED");
    }

    @Test
    void aStatusThatWouldMoveBackwardsIsStaleEvenWithANewerVersion() { // BR-10 rank rule
        orderStatus("SHIPPED", 4, T);
        pumpEventsUntil(() -> "SHIPPED".equals(lastStatusWritten()));
        UUID back = orderStatus("PICKING", 5, T.plusSeconds(10)); // e.g. a correction made in the ERP

        pumpEventsUntil(() -> !erpInboxStatus(back).equals("RECEIVED"));

        assertThat(erpInboxStatus(back)).isEqualTo("STALE");
        assertThat(jdbc.sql("SELECT outcome_note FROM messaging.inbox_event WHERE event_id = :e")
                .param("e", back.toString()).query(String.class).single()).contains("BR-10");
        assertThat(lastStatusWritten()).isEqualTo("SHIPPED");
        assertThat(jdbc.sql("SELECT erp_version FROM sync.sync_record WHERE entity = 'opportunity'")
                .query(Long.class).single()).as("the version is taken; a later v4 copy is stale too").isEqualTo(5);
    }

    private boolean writerIdle() {
        return jdbc.sql("SELECT count(*) FROM sfwriter.sf_write_request WHERE status IN ('PENDING','IN_FLIGHT')")
                .query(Long.class).single() == 0;
    }

    private String lastStatusWritten() {
        var all = sf.findAll(patchRequestedFor(urlEqualTo(COMPOSITE)));
        return all.isEmpty() ? "NONE"
                : all.getLast().getBodyAsString().replaceAll("(?s).*\"SB_ERP_Order_Status__c\":\"(\\w+)\".*", "$1");
    }
}
