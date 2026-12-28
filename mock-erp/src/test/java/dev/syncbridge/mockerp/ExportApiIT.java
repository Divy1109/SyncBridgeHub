package dev.syncbridge.mockerp;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** ERPAPI-11 to ERPAPI-16: export pages and single reads that reconciliation compares against (WF-11). */
class ExportApiIT extends AbstractMockErpIT {

    private final JsonMapper json = JsonMapper.builder().build();

    @Test // TS-012 (support): every changed product is exported once across cursor pages, in change order
    void exportPagesEveryChangedRowOnceInChangeOrder() throws Exception {
        jdbc.sql("UPDATE erp.product SET updated_at = TIMESTAMPTZ '2026-12-12 09:00:00Z' + "
                + "(CASE id WHEN 'P-000103' THEN 1 WHEN 'P-000101' THEN 2 ELSE 3 END) * INTERVAL '1 minute'").update();
        List<String> ids = new ArrayList<>();
        String cursor = null;
        int pages = 0;
        do {
            JsonNode page = get("/erp/v1/products?modifiedSince=2026-12-12T09:00:00Z&limit=2"
                    + (cursor == null ? "" : "&cursor=" + cursor));
            page.path("items").forEach(i -> ids.add(i.path("id").asString()));
            cursor = page.path("nextCursor").isNull() ? null : page.path("nextCursor").asString();
            pages++;
        } while (cursor != null);
        assertThat(ids).containsExactly("P-000103", "P-000101", "P-000102");
        assertThat(pages).isEqualTo(2);

        assertThat(get("/erp/v1/products?modifiedSince=2026-12-12T09:02:30Z").path("items"))
                .extracting(i -> i.path("id").asString()).containsExactly("P-000102");
    }

    @Test // FR-45 (support): single reads by ID and price key, 404 when absent, 400 on a bad limit
    void singleReadsAnswerByKeyAndRejectBadLimits() throws Exception {
        JsonNode price = get("/erp/v1/prices/P-000101:INR");
        assertThat(price.path("listPriceMinor").asLong()).isEqualTo(1_250_000L);
        assertThat(get("/erp/v1/products/P-000102").path("sku").asString()).isNotBlank();
        assertThat(send("GET", "/erp/v1/prices/P-000101:USD", null, null).statusCode()).isEqualTo(404);
        assertThat(send("GET", "/erp/v1/prices?limit=500", null, null).statusCode()).isEqualTo(400);
    }

    private JsonNode get(String path) throws Exception {
        HttpResponse<String> r = send("GET", path, null, null);
        assertThat(r.statusCode()).as(r.body()).isEqualTo(200);
        return json.readTree(r.body());
    }
}
