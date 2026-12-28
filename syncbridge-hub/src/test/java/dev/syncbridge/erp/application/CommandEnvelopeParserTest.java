package dev.syncbridge.erp.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import dev.syncbridge.erp.api.ErpCommandType;
import dev.syncbridge.erp.port.ErpClient.ErpCall;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

/** WF-06 step 1 (POISON detection) and the command → ERP call mapping of docs/12 §3.4. */
class CommandEnvelopeParserTest {

    static final String ADDRESS = """
            {"street":"14 Harbour Road","city":"Pune","state":"MH","postalCode":"411001","country":"IN"}""";
    final CommandEnvelopeParser parser = new CommandEnvelopeParser(JsonMapper.builder().build());

    static String envelope(String type, String payload) {
        return """
                {"messageId":"0193b8e2-7d11-7000-8000-0000000000c2","commandId":"0193b8e2-7d11-7000-8000-0000000000c2",
                 "type":"%s","schemaVersion":1,"occurredAt":"2026-12-12T09:41:05.920Z",
                 "correlationId":"0193b8e2-7c41-7a10-9a8e-2f4c5d6e7f80","causationRef":"saga:s:STEP:1","replayOf":null,
                 "aggregate":{"type":"order","id":"006J000000NwTrAIAV"},"payload":%s,"futureField":true}"""
                .formatted(type, payload);
    }

    ErpCall call(String type, String payload) {
        return parser.call(parser.parse(envelope(type, payload)));
    }

    @Test
    void parsesTheEnvelopeAndIgnoresUnknownFields() {
        ErpCommand c = parser.parse(envelope("ReserveStock", "{\"erpOrderId\":\"SO-000123\"}"));

        assertThat(c.type()).isEqualTo(ErpCommandType.RESERVE_STOCK);
        assertThat(c.commandId().toString()).isEqualTo("0193b8e2-7d11-7000-8000-0000000000c2");
        assertThat(c.aggregateId()).isEqualTo("006J000000NwTrAIAV");
        assertThat(c.causationRef()).isEqualTo("saga:s:STEP:1");
        assertThat(c.replayOf()).isNull();
    }

    @Test
    void mapsEveryCommandToItsErpEndpoint() {
        assertThat(call("EnsureCustomer", "{\"sfAccountId\":\"001J000000NwTrAIAQ\",\"name\":\"Northwind\","
                + "\"shippingAddress\":" + ADDRESS + "}"))
                .extracting(ErpCall::method, ErpCall::path).containsExactly("PUT",
                        "/customers/by-external-ref/001J000000NwTrAIAQ");
        assertThat(call("ReserveStock", "{\"erpOrderId\":\"SO-000123\"}").path())
                .isEqualTo("/orders/SO-000123/reservations");
        assertThat(call("ConfirmSalesOrder", "{\"erpOrderId\":\"SO-000123\",\"reservationId\":\"R-000077\"}").path())
                .isEqualTo("/orders/SO-000123/confirmation");
        assertThat(call("ReleaseReservation", "{\"reservationId\":\"R-000077\"}").path())
                .isEqualTo("/reservations/R-000077/release");
        ErpCall cancel = call("CancelSalesOrder", "{\"erpOrderId\":\"SO-000123\",\"reason\":\"out of stock\"}");
        assertThat(cancel.path()).isEqualTo("/orders/SO-000123/cancellation");
        assertThat(cancel.jsonBody()).isEqualTo("{\"reason\":\"out of stock\"}");
        ErpCall address = call("UpsertCustomerAddress", "{\"erpCustomerId\":\"C-000045\",\"address\":" + ADDRESS
                + ",\"expectedVersion\":3}");
        assertThat(address).extracting(ErpCall::method, ErpCall::path, ErpCall::ifMatch)
                .containsExactly("PUT", "/customers/C-000045/shipping-address", "\"3\"");
        ErpCall create = call("CreateSalesOrder", """
                {"externalRef":"006J000000NwTrAIAV","customerId":"C-000045","currency":"INR","shippingAddress":%s,
                 "lines":[{"lineNo":1,"productId":"P-000101","sku":"SKU-PUMP-100","quantity":10,"unitPriceMinor":1250000}]}"""
                .formatted(ADDRESS));
        assertThat(create).extracting(ErpCall::method, ErpCall::path).containsExactly("POST", "/orders");
        assertThat(create.jsonBody()).contains("\"externalRef\":\"006J000000NwTrAIAV\"");
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "not json",
            "[1,2]",
            "{\"type\":\"ReserveStock\",\"schemaVersion\":1,\"payload\":{}}",
            "{\"messageId\":\"0193b8e2-7d11-7000-8000-0000000000c2\",\"commandId\":\"nope\",\"type\":\"ReserveStock\","
                    + "\"schemaVersion\":1,\"aggregate\":{\"id\":\"x\"},\"payload\":{}}"})
    void malformedEnvelopesArePoison(String body) {
        assertThatThrownBy(() -> parser.parse(body)).isInstanceOf(PoisonCommandException.class);
    }

    @Test
    void unknownTypesVersionsAndMissingFieldsArePoison() {
        assertThatThrownBy(() -> parser.parse(envelope("ShipOrder", "{}"))).isInstanceOf(PoisonCommandException.class)
                .hasMessageContaining("Unknown command type");
        assertThatThrownBy(() -> parser.parse(envelope("ReserveStock", "{}").replace("\"schemaVersion\":1",
                "\"schemaVersion\":2"))).isInstanceOf(PoisonCommandException.class);
        assertThatThrownBy(() -> call("ReserveStock", "{}")).isInstanceOf(PoisonCommandException.class)
                .hasMessageContaining("erpOrderId");
        assertThatThrownBy(() -> call("CreateSalesOrder", "{\"externalRef\":\"x\",\"customerId\":\"C-1\","
                + "\"currency\":\"INR\",\"shippingAddress\":" + ADDRESS + ",\"lines\":[]}"))
                .isInstanceOf(PoisonCommandException.class);
        assertThatThrownBy(() -> call("UpsertCustomerAddress", "{\"erpCustomerId\":\"C-1\",\"address\":" + ADDRESS
                + "}")).isInstanceOf(PoisonCommandException.class);
    }

    @Test
    void pathSegmentsAreEncoded() {
        assertThat(call("ReserveStock", "{\"erpOrderId\":\"SO/../admin\"}").path())
                .isEqualTo("/orders/SO%2F..%2Fadmin/reservations");
    }
}
