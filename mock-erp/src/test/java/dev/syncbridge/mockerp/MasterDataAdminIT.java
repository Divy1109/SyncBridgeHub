package dev.syncbridge.mockerp;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** ERPADM-09, ERPADM-10 and ERPADM-06 (docs/12 §3.2): master-data edits emit MSG-12/MSG-13; redelivery copies. */
class MasterDataAdminIT extends AbstractMockErpIT {

    private List<Map<String, Object>> outbox() {
        return jdbc.sql("""
                SELECT event_id, event_type, group_id, copy_no, payload -> 'payload' ->> 'version' AS version
                  FROM erp.erp_outbox ORDER BY id""").query().listOfRows();
    }

    @Test
    void productEditEmitsProductUpsertedWithTheNewVersion() throws Exception { // ERPADM-09, MSG-12, UC-06
        var r = send("PATCH", "/erp/admin/products/P-000103", "{\"name\":\"Mechanical seal 5 (v2)\",\"active\":false}",
                null);

        assertThat(r.statusCode()).isEqualTo(200);
        assertThat(r.body()).contains("\"version\":2", "\"active\":false");
        assertThat(outbox()).singleElement().satisfies(e -> assertThat(e)
                .containsEntry("event_type", "ProductUpserted").containsEntry("group_id", "product:P-000103")
                .containsEntry("version", "2").containsEntry("copy_no", 0));
        assertThat(send("PATCH", "/erp/admin/products/P-999999", "{\"active\":false}", null).statusCode())
                .isEqualTo(404);
    }

    @Test
    void priceEditEmitsPriceChangedForTheProductAndCurrency() throws Exception { // ERPADM-10, MSG-13, UC-06
        var r = send("PUT", "/erp/admin/prices/P-000101:INR", "{\"listPriceMinor\":1300000}", null);

        assertThat(r.statusCode()).isEqualTo(200);
        assertThat(outbox()).singleElement().satisfies(e -> assertThat(e)
                .containsEntry("event_type", "PriceChanged").containsEntry("group_id", "price:P-000101:INR"));
        assertThat(send("PUT", "/erp/admin/prices/P-000101:EUR", "{\"listPriceMinor\":1}", null).statusCode())
                .isEqualTo(404);
        assertThat(send("PUT", "/erp/admin/prices/P-000101:INR", "{\"listPriceMinor\":-1}", null).statusCode())
                .isEqualTo(400);
    }

    @Test
    void redeliveryQueuesCopiesAfterTheNewerEvent() throws Exception { // ERPADM-06, UC-16 (FC-09, FC-10)
        send("PATCH", "/erp/admin/products/P-000102", "{\"name\":\"Gate valve 20 mm (a)\"}", null);
        UUID older = (UUID) outbox().getFirst().get("event_id");
        assertThat(send("POST", "/erp/admin/events/" + older + "/redeliver", "{\"copies\":2,\"outOfOrder\":true}",
                null).statusCode()).as("nothing newer to overtake yet").isEqualTo(409);
        send("PATCH", "/erp/admin/products/P-000102", "{\"name\":\"Gate valve 20 mm (b)\"}", null);

        var r = send("POST", "/erp/admin/events/" + older + "/redeliver", "{\"copies\":2,\"outOfOrder\":true}", null);

        assertThat(r.statusCode()).isEqualTo(202);
        assertThat(outbox()).extracting(e -> e.get("version") + "/" + e.get("copy_no"))
                .containsExactly("2/0", "3/0", "2/1", "2/2");
        assertThat(send("POST", "/erp/admin/events/" + UUID.randomUUID() + "/redeliver", "{\"copies\":1}", null)
                .statusCode()).isEqualTo(404);
        assertThat(send("POST", "/erp/admin/events/" + older + "/redeliver", "{\"copies\":9}", null).statusCode())
                .isEqualTo(400);
    }
}
