package dev.syncbridge.sync;

import static com.github.tomakehurst.wiremock.client.WireMock.patchRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.Test;

/** FC-10: duplicate ERP callbacks apply once (FR-24). */
class ErpEventDedupIT extends AbstractErpEventIT {

    @Test
    void duplicateCallbacksApplyOnce() { // TS-110, FC-10
        UUID shipped = UUID.randomUUID();
        // ERPADM-06 copies: 3 — the original and two redeliveries, each a separate SQS message
        for (int copy = 0; copy < 3; copy++) {
            publishOrderStatus(shipped, copy, "SHIPPED", 4, T);
        }
        intakeAll(1);

        pumpEventsUntil(() -> jdbc.sql("""
                SELECT count(*) FROM sfwriter.sf_write_request WHERE status = 'SUCCEEDED'""").query(Long.class)
                .single() == 1);
        // two more polls: nothing left to deliver or write
        events.pollOnce();
        writer.pollOnce();

        assertThat(inboxRows()).as("one inbox row per event ID").isEqualTo(1);
        assertThat(erpInboxStatus(shipped)).isEqualTo("PROCESSED");
        assertThat(sf.findAll(patchRequestedFor(urlEqualTo(COMPOSITE)))).as("one Salesforce write").hasSize(1);
        assertThat(jdbc.sql("SELECT count(*) FROM messaging.message_failure").query(Long.class).single()).isZero();
    }
}
