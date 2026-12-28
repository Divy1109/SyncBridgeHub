package dev.syncbridge.salesforce.adapter.http;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.syncbridge.ingest.application.SnapshotQueries;
import java.time.Instant;
import org.junit.jupiter.api.Test;

/** Bulk API 2.0 CSV and the SOQL built for backfill (INT-03, WF-09). */
class SoqlQueryGatewayTest {

    @Test
    void csvKeepsQuotedCommasQuotesAndLineBreaksAndReadsEmptyAsNull() {
        String q = "\"";
        var rows = SoqlQueryGateway.Csv.parse(q + "Id" + q + "," + q + "Name" + q + "," + q + "ShippingStreet" + q
                + "\n" + q + "001J000000NwTrAIAQ" + q + "," + q + "Northwind, " + q + q + "Pune" + q + q + q + ","
                + q + "14 Harbour Road\nGate 2" + q + "\r\n"
                + q + "001J000000CtPmAIAQ" + q + "," + q + "Contoso" + q + "," + q + q + "\n");

        assertThat(rows).hasSize(2);
        assertThat(rows.get(0)).containsEntry("Name", "Northwind, \"Pune\"")
                .containsEntry("ShippingStreet", "14 Harbour Road\nGate 2");
        assertThat(rows.get(1)).containsEntry("ShippingStreet", null);
    }

    @Test
    void windowIsWidenedToWholeSecondsAndIdsAreCheckedBeforeTheyEnterSoql() {
        assertThat(SnapshotQueries.window("account", Instant.parse("2026-12-12T08:00:00.400Z"),
                Instant.parse("2026-12-12T09:00:00.200Z")))
                .contains("WHERE SystemModstamp >= 2026-12-12T08:00:00Z AND SystemModstamp <= 2026-12-12T09:00:01Z")
                .endsWith("ORDER BY SystemModstamp, Id");
        assertThat(SnapshotQueries.timestamp("2026-12-12T08:30:00.000+0000"))
                .isEqualTo(Instant.parse("2026-12-12T08:30:00Z"));
        assertThatThrownBy(() -> SnapshotQueries.byId("account", "001' OR Name != '"))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
