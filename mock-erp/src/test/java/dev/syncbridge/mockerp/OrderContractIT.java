package dev.syncbridge.mockerp;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.http.HttpResponse;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** TS-026: the mock ERP order, reservation and address endpoints match docs/12 §3.2 (ERPAPI-03–10, ERPADM-04/07/08). */
class OrderContractIT extends AbstractMockErpIT {

    static final String OPP = "006J000000NwTrAIAV";
    static final String ADDRESS = """
            {"street":"14 Harbour Road","city":"Pune","state":"MH","postalCode":"411001","country":"IN"}""";

    @Autowired
    JsonMapper json;
    String customerId;

    @BeforeEach
    void customer() throws Exception {
        customerId = body(send("PUT", "/erp/v1/customers/by-external-ref/001J000000NwTrAIAQ",
                "{\"name\":\"Northwind Traders\",\"shippingAddress\":" + ADDRESS + "}", UUID.randomUUID()))
                .get("id").asString();
    }

    String order(String externalRef, String sku3, int qty3) {
        return """
                {"externalRef":"%s","customerId":"%s","currency":"INR","shippingAddress":%s,
                 "lines":[{"lineNo":1,"productId":"P-000101","sku":"SKU-PUMP-100","quantity":10,"unitPriceMinor":1250000},
                          {"lineNo":2,"productId":"P-000102","sku":"SKU-VALVE-020","quantity":4,"unitPriceMinor":180000}%s]}"""
                .formatted(externalRef, customerId, ADDRESS, sku3 == null ? "" : """
                        ,{"lineNo":3,"productId":"P-000103","sku":"%s","quantity":%d,"unitPriceMinor":25000}"""
                        .formatted(sku3, qty3));
    }

    JsonNode body(HttpResponse<String> r) {
        return json.readTree(r.body());
    }

    String create() throws Exception {
        HttpResponse<String> r = send("POST", "/erp/v1/orders", order(OPP, null, 0), UUID.randomUUID());
        assertThat(r.statusCode()).isEqualTo(201);
        return body(r).get("id").asString();
    }

    @Test
    void createIsIdempotentAndTotalsAreComputedInMinorUnits() throws Exception { // ERPAPI-04, ERP-08, INV-09
        UUID key = UUID.randomUUID();
        HttpResponse<String> first = send("POST", "/erp/v1/orders", order(OPP, null, 0), key);
        HttpResponse<String> replay = send("POST", "/erp/v1/orders", order(OPP, null, 0), key);
        HttpResponse<String> reused = send("POST", "/erp/v1/orders", order("006J000000NwTsBIAV", null, 0), key);

        assertThat(first.statusCode()).isEqualTo(201);
        JsonNode o = body(first);
        assertThat(o.get("id").asString()).matches("SO-\\d{6}");
        assertThat(o.get("status").asString()).isEqualTo("CREATED");
        assertThat(o.get("totalMinor").asLong()).isEqualTo(13_220_000L);
        assertThat(o.get("version").asLong()).isEqualTo(1);
        assertThat(replay.statusCode()).isEqualTo(201);
        assertThat(body(replay)).isEqualTo(o);
        assertThat(reused.statusCode()).isEqualTo(422);
        assertThat(body(reused).get("code").asString()).isEqualTo("idempotency-key-reused");
        assertThat(jdbc.sql("SELECT count(*) FROM erp.sales_order").query(Long.class).single()).isEqualTo(1);
    }

    @Test
    void secondOrderForTheSameOpportunityAnswersOrderExistsWithMatches() throws Exception { // ERPAPI-04, BR-01
        String id = create();

        HttpResponse<String> same = send("POST", "/erp/v1/orders", order(OPP, null, 0), UUID.randomUUID());
        HttpResponse<String> different = send("POST", "/erp/v1/orders", order(OPP, "SKU-SEAL-005", 1),
                UUID.randomUUID());

        assertThat(same.statusCode()).isEqualTo(409);
        assertThat(body(same).get("code").asString()).isEqualTo("order-exists");
        assertThat(body(same).get("orderId").asString()).isEqualTo(id);
        assertThat(body(same).get("matches").asBoolean()).isTrue();
        assertThat(body(different).get("matches").asBoolean()).isFalse();
    }

    @Test
    void unknownProductOrCustomerIsUnprocessable() throws Exception { // ERPAPI-04
        HttpResponse<String> product = send("POST", "/erp/v1/orders", order(OPP, "SKU-NOPE-999", 1), UUID.randomUUID());
        HttpResponse<String> customer = send("POST", "/erp/v1/orders",
                order(OPP, null, 0).replace(customerId, "C-999999"), UUID.randomUUID());

        assertThat(product.statusCode()).isEqualTo(422);
        assertThat(body(product).get("code").asString()).isEqualTo("unknown-product");
        assertThat(customer.statusCode()).isEqualTo(422);
        assertThat(body(customer).get("code").asString()).isEqualTo("unknown-customer");
        assertThat(jdbc.sql("SELECT count(*) FROM erp.sales_order").query(Long.class).single()).isZero();
    }

    @Test
    void readEndpointsReturnTheOrderByIdAndByExternalRef() throws Exception { // ERPAPI-05, ERPAPI-06
        String id = create();

        HttpResponse<String> byId = send("GET", "/erp/v1/orders/" + id, null, null);
        assertThat(byId.statusCode()).isEqualTo(200);
        assertThat(byId.headers().firstValue("ETag")).contains("\"1\"");
        assertThat(body(byId).get("lines")).hasSize(2);
        assertThat(body(send("GET", "/erp/v1/orders?externalRef=" + OPP, null, null)).get("items")).hasSize(1);
        assertThat(body(send("GET", "/erp/v1/orders?externalRef=006J000000XXXXXAAA", null, null)).get("items"))
                .isEmpty();
        assertThat(send("GET", "/erp/v1/orders/SO-999999", null, null).statusCode()).isEqualTo(404);
    }

    @Test
    void reservationHoldsStockAllOrNothingAndReportsShortages() throws Exception { // ERPAPI-07, UC-02
        String id = create();
        UUID key = UUID.randomUUID();
        HttpResponse<String> held = send("POST", "/erp/v1/orders/" + id + "/reservations", "{}", key);
        assertThat(held.statusCode()).isEqualTo(201);
        assertThat(body(held).get("reservationId").asString()).matches("R-\\d{6}");
        assertThat(body(held).get("status").asString()).isEqualTo("HELD");
        assertThat(jdbc.sql("SELECT reserved FROM erp.stock_item WHERE product_id = 'P-000101'").query(Integer.class)
                .single()).isEqualTo(10);
        assertThat(send("POST", "/erp/v1/orders/" + id + "/reservations", "{}", UUID.randomUUID()).statusCode())
                .as("already held").isEqualTo(200);

        HttpResponse<String> short1 = send("POST", "/erp/v1/orders", order("006J000000NwTsBIAV", "SKU-SEAL-005", 10),
                UUID.randomUUID());
        String second = body(short1).get("id").asString();
        UUID shortKey = UUID.randomUUID();
        HttpResponse<String> out = send("POST", "/erp/v1/orders/" + second + "/reservations", "{}", shortKey);
        assertThat(out.statusCode()).isEqualTo(409);
        JsonNode shortage = body(out).get("shortages").get(0);
        assertThat(Map.of("sku", shortage.get("sku").asString(), "requested", shortage.get("requested").asInt(),
                "available", shortage.get("available").asInt()))
                .isEqualTo(Map.of("sku", "SKU-SEAL-005", "requested", 10, "available", 6));
        assertThat(jdbc.sql("SELECT reserved FROM erp.stock_item WHERE product_id = 'P-000101'").query(Integer.class)
                .single()).as("nothing of the failed order was held").isEqualTo(10);
        assertThat(send("POST", "/erp/v1/orders/" + second + "/reservations", "{}", shortKey).statusCode())
                .as("the stored 409 is replayed").isEqualTo(409);
    }

    @Test
    void confirmationNeedsAHeldReservationAndEmitsAStatusEvent() throws Exception { // ERPAPI-08, MSG-10
        String id = create();
        assertThat(send("POST", "/erp/v1/orders/" + id + "/confirmation", "{}", UUID.randomUUID()).statusCode())
                .isEqualTo(409);
        send("POST", "/erp/v1/orders/" + id + "/reservations", "{}", UUID.randomUUID());
        UUID key = UUID.randomUUID();

        HttpResponse<String> confirmed = send("POST", "/erp/v1/orders/" + id + "/confirmation", "{}", key);

        assertThat(confirmed.statusCode()).isEqualTo(200);
        assertThat(body(confirmed).get("status").asString()).isEqualTo("CONFIRMED");
        assertThat(body(confirmed).get("version").asLong()).isEqualTo(2);
        Map<String, Object> event = jdbc.sql("""
                SELECT event_type, group_id, payload -> 'payload' ->> 'status' AS status,
                       payload -> 'payload' -> 'causedBy' ->> 'commandId' AS cause
                  FROM erp.erp_outbox""").query().singleRow();
        assertThat(event).containsEntry("event_type", "SalesOrderStatusChanged")
                .containsEntry("group_id", "sales-order:" + id).containsEntry("status", "CONFIRMED")
                .containsEntry("cause", key.toString());
        assertThat(send("POST", "/erp/v1/orders/" + id + "/cancellation", "{\"reason\":\"late\"}", UUID.randomUUID())
                .statusCode()).as("no cancel after the pivot").isEqualTo(409);
    }

    @Test
    void cancellationAndReleaseAreIdempotentByState() throws Exception { // ERPAPI-09, ERPAPI-10 (C2, C3)
        String id = create();
        String reservation = body(send("POST", "/erp/v1/orders/" + id + "/reservations", "{}", UUID.randomUUID()))
                .get("reservationId").asString();

        assertThat(body(send("POST", "/erp/v1/reservations/" + reservation + "/release", "{}", UUID.randomUUID()))
                .get("status").asString()).isEqualTo("RELEASED");
        assertThat(send("POST", "/erp/v1/reservations/" + reservation + "/release", "{}", UUID.randomUUID())
                .statusCode()).isEqualTo(200);
        assertThat(jdbc.sql("SELECT sum(reserved) FROM erp.stock_item").query(Long.class).single()).isZero();
        assertThat(body(send("POST", "/erp/v1/orders/" + id + "/cancellation", "{\"reason\":\"out of stock\"}",
                UUID.randomUUID())).get("status").asString()).isEqualTo("CANCELLED");
        assertThat(send("POST", "/erp/v1/orders/" + id + "/cancellation", "{}", UUID.randomUUID()).statusCode())
                .isEqualTo(200);
        assertThat(send("POST", "/erp/v1/reservations/R-999999/release", "{}", UUID.randomUUID()).statusCode())
                .isEqualTo(404);
    }

    @Test
    void addressUpdateUsesIfMatchAndVersionsIncrease() throws Exception { // ERPAPI-03, MSG-11
        String moved = ADDRESS.replace("14 Harbour Road", "7 Dock Street");
        HttpResponse<String> stale = sendWithIfMatch(customerId, moved, "\"5\"");
        assertThat(stale.statusCode()).isEqualTo(412);
        assertThat(body(stale).get("code").asString()).isEqualTo("version-mismatch");
        assertThat(body(stale).get("current").get("version").asLong()).isEqualTo(1);

        HttpResponse<String> ok = sendWithIfMatch(customerId, moved, "\"1\"");

        assertThat(ok.statusCode()).isEqualTo(200);
        assertThat(body(ok).get("version").asLong()).isEqualTo(2);
        assertThat(jdbc.sql("SELECT event_type FROM erp.erp_outbox").query(String.class).single())
                .isEqualTo("CustomerAddressChanged");
    }

    @Test
    void fulfilmentMovesForwardAndShippingConsumesTheReservation() throws Exception { // ERPADM-04, BR-10
        String id = create();
        String reservation = body(send("POST", "/erp/v1/orders/" + id + "/reservations", "{}", UUID.randomUUID()))
                .get("reservationId").asString();
        send("POST", "/erp/v1/orders/" + id + "/confirmation", "{}", UUID.randomUUID());

        assertThat(send("POST", "/erp/admin/orders/" + id + "/fulfilment", "{\"status\":\"SHIPPED\"}", null)
                .statusCode()).isEqualTo(200);
        assertThat(send("POST", "/erp/admin/orders/" + id + "/fulfilment", "{\"status\":\"PICKING\"}", null)
                .statusCode()).as("never backwards").isEqualTo(409);
        assertThat(jdbc.sql("SELECT on_hand, reserved FROM erp.stock_item WHERE product_id = 'P-000101'")
                .query().singleRow()).containsEntry("on_hand", 40).containsEntry("reserved", 0);
        assertThat(send("POST", "/erp/v1/reservations/" + reservation + "/release", "{}", UUID.randomUUID())
                .statusCode()).as("consumed").isEqualTo(409);
        assertThat(jdbc.sql("SELECT count(*) FROM erp.erp_outbox WHERE event_type = 'SalesOrderStatusChanged'")
                .query(Long.class).single()).isEqualTo(2);
    }

    @Test
    void silentEditMovesTheVersionWithoutAnEvent() throws Exception { // ERPADM-08, FC-35 input
        String id = create();

        assertThat(send("PATCH", "/erp/admin/silent/order/" + id, "{\"field\":\"status\",\"value\":\"CANCELLED\"}",
                null).statusCode()).isEqualTo(200);
        assertThat(send("PATCH", "/erp/admin/silent/price/P-000101:INR",
                "{\"field\":\"unitPriceMinor\",\"value\":1300000}", null).statusCode()).isEqualTo(200);
        assertThat(send("PATCH", "/erp/admin/silent/customer/" + customerId,
                "{\"field\":\"shippingAddress\",\"value\":" + ADDRESS.replace("Pune", "Mumbai") + "}", null)
                .statusCode()).isEqualTo(200);

        assertThat(jdbc.sql("SELECT version FROM erp.sales_order WHERE id = :id").param("id", id).query(Long.class)
                .single()).isEqualTo(2);
        assertThat(jdbc.sql("SELECT version FROM erp.customer WHERE id = :id").param("id", customerId)
                .query(Long.class).single()).isEqualTo(2);
        assertThat(jdbc.sql("SELECT count(*) FROM erp.erp_outbox").query(Long.class).single()).isZero();
    }

    @Test
    void stockCannotDropBelowReserved() throws Exception { // ERPADM-07
        String id = create();
        send("POST", "/erp/v1/orders/" + id + "/reservations", "{}", UUID.randomUUID());

        assertThat(send("PUT", "/erp/admin/stock/P-000101", "{\"onHand\":6}", null).statusCode()).isEqualTo(409);
        assertThat(send("PUT", "/erp/admin/stock/P-000101", "{\"onHand\":12}", null).statusCode()).isEqualTo(200);
    }

    private HttpResponse<String> sendWithIfMatch(String id, String address, String ifMatch) throws Exception {
        java.net.http.HttpRequest req = java.net.http.HttpRequest.newBuilder(
                        java.net.URI.create("http://localhost:" + port + "/erp/v1/customers/" + id + "/shipping-address"))
                .header("X-ERP-Api-Key", API_KEY).header("Content-Type", "application/json")
                .header("Idempotency-Key", UUID.randomUUID().toString()).header("If-Match", ifMatch)
                .PUT(java.net.http.HttpRequest.BodyPublishers.ofString(address)).build();
        return http.send(req, HttpResponse.BodyHandlers.ofString());
    }
}
