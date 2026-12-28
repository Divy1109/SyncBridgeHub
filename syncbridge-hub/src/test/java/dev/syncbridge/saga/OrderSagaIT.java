package dev.syncbridge.saga;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.patch;
import static com.github.tomakehurst.wiremock.client.WireMock.patchRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.put;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import com.github.tomakehurst.wiremock.client.MappingBuilder;
import dev.syncbridge.fixtures.AbstractOrderIT;
import dev.syncbridge.fixtures.Northwind;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class OrderSagaIT extends AbstractOrderIT {

    private void erpAnswers(MappingBuilder request, int status, String body) {
        erp.stubFor(request.willReturn(aResponse().withStatus(status).withHeader("Content-Type", "application/json")
                .withBody(body)));
    }

    /** Each composite call carries one record here (Account and Opportunity go in separate batches). */
    private void salesforceAccepts() {
        sf.stubFor(patch(urlEqualTo(COMPOSITE)).willReturn(aResponse().withStatus(200)
                .withHeader("Content-Type", "application/json")
                .withBody("[{\"id\":\"" + Northwind.OPPORTUNITY_WORKED + "\",\"success\":true,\"errors\":[]}]")));
    }

    @Test
    void workedExampleBecomesSo000123AndSalesforceShowsSynced() { // TS-001, UC-01, FR-16, FR-17
        erpAnswers(put(urlEqualTo("/erp/v1/customers/by-external-ref/" + Northwind.ACCOUNT_NORTHWIND)), 201, """
                {"id":"C-000045","externalRef":"001J000000NwTrAIAQ","name":"Northwind Traders","version":1}""");
        erpAnswers(post(urlEqualTo("/erp/v1/orders")), 201, """
                {"id":"SO-000123","externalRef":"006J000000NwTrAIAV","status":"CREATED","totalMinor":13220000,
                 "currency":"INR","version":1}""");
        erpAnswers(post(urlEqualTo("/erp/v1/orders/SO-000123/reservations")), 201,
                "{\"reservationId\":\"R-000077\",\"status\":\"HELD\",\"lines\":[]}");
        erpAnswers(post(urlEqualTo("/erp/v1/orders/SO-000123/confirmation")), 200,
                "{\"id\":\"SO-000123\",\"status\":\"CONFIRMED\",\"version\":2}");
        salesforceAccepts();
        long event = storeOrderEvent("pe-worked", Northwind.WORKED_SNAPSHOT_JSON);

        pumpUntil(() -> sagaStatus().equals("COMPLETED"));

        assertThat(inboxStatus(event)).isEqualTo("PROCESSED");
        assertThat(steps()).extracting(r -> r.get("step") + ":" + r.get("status")).containsExactly(
                "ENSURE_CUSTOMER:SUCCEEDED", "CREATE_ORDER:SUCCEEDED", "RESERVE_STOCK:SUCCEEDED",
                "CONFIRM_ORDER:SUCCEEDED", "WRITE_BACK:SUCCEEDED");
        Map<String, Object> saga = jdbc.sql("""
                SELECT pivot_passed, context->>'erpOrderId' AS order_id, (context->'order'->>'totalMinor')::bigint AS total,
                       step_deadline_at IS NULL AS no_deadline, completed_at IS NOT NULL AS completed
                  FROM saga.saga_instance WHERE business_key = :k""")
                .param("k", Northwind.OPPORTUNITY_WORKED).query().singleRow();
        assertThat(saga).containsEntry("pivot_passed", true).containsEntry("order_id", "SO-000123")
                .containsEntry("total", Northwind.WORKED_TOTAL_MINOR).containsEntry("no_deadline", true)
                .containsEntry("completed", true);
        erp.verify(1, postRequestedFor(urlEqualTo("/erp/v1/orders"))
                .withHeader("Idempotency-Key", matchingUuid())
                .withRequestBody(equalToJson("""
                        {"externalRef":"006J000000NwTrAIAV","customerId":"C-000045","currency":"INR",
                         "shippingAddress":{"street":"14 Harbour Road","city":"Pune","state":"MH","postalCode":"411001",
                                            "country":"IN"},
                         "lines":[{"lineNo":1,"productId":"P-000101","sku":"SKU-PUMP-100","quantity":10,"unitPriceMinor":1250000},
                                  {"lineNo":2,"productId":"P-000102","sku":"SKU-VALVE-020","quantity":4,"unitPriceMinor":180000}]}""")));
        sf.verify(1, patchRequestedFor(urlEqualTo(COMPOSITE))
                .withHeader("Sforce-Call-Options", equalTo("client=SyncBridge"))
                .withRequestBody(matchingJsonPath("$.records[0].attributes.type", equalTo("Opportunity")))
                .withRequestBody(matchingJsonPath("$.records[0].SB_ERP_Order_Id__c", equalTo("SO-000123")))
                .withRequestBody(matchingJsonPath("$.records[0].SB_Sync_Status__c", equalTo("SYNCED")))
                .withRequestBody(matchingJsonPath("$.records[0].SB_Correlation_Id__c", equalTo(CORRELATION))));
        sf.verify(1, patchRequestedFor(urlEqualTo(COMPOSITE))
                .withRequestBody(matchingJsonPath("$.records[0].id", equalTo(Northwind.ACCOUNT_NORTHWIND)))
                .withRequestBody(matchingJsonPath("$.records[0].SB_ERP_Customer_Id__c", equalTo("C-000045")))
                // FC-45: the linked Account shows SYNCED and when, not empty fields
                .withRequestBody(matchingJsonPath("$.records[0].SB_Sync_Status__c", equalTo("SYNCED")))
                .withRequestBody(matchingJsonPath("$.records[0].SB_Last_Synced_At__c")));
        assertThat(jdbc.sql("""
                SELECT request_summary::text FROM saga.saga_step_log WHERE step = 'ENSURE_CUSTOMER'""")
                .query(String.class).single()).as("ENT-11 keeps a masked summary")
                .contains(Northwind.ACCOUNT_NORTHWIND).doesNotContain("Harbour").doesNotContain("Northwind Traders");
        assertThat(jdbc.sql("""
                SELECT DISTINCT message_group_id FROM messaging.outbox_event""").query(String.class).list())
                .containsExactly("order:" + Northwind.OPPORTUNITY_WORKED);
    }

    @Test
    void unmappedProductFailsValidationWithoutErpCalls() { // TS-002, BR-02
        String snapshot = Northwind.WORKED_SNAPSHOT_JSON.replace("\"erpProductId\":\"P-000102\"",
                "\"erpProductId\":null");
        salesforceAccepts();
        long event = storeOrderEvent("pe-unmapped", snapshot);

        pumpUntil(() -> sagaStatus().equals("COMPENSATED"));

        assertThat(inboxStatus(event)).isEqualTo("PROCESSED");
        assertThat(steps()).extracting(r -> r.get("step") + ":" + r.get("status"))
                .containsExactly("WRITE_BACK_FAILURE:SUCCEEDED");
        assertThat(erp.getAllServeEvents()).as("no ERP call").isEmpty();
        assertThat(jdbc.sql("SELECT count(*) FROM messaging.outbox_event").query(Long.class).single()).isZero();
        assertThat(jdbc.sql("SELECT failure_reason FROM saga.saga_instance WHERE business_key = :k")
                .param("k", Northwind.OPPORTUNITY_WORKED).query(String.class).single())
                .startsWith("MAPPING_MISSING").contains("lines[1].productId");
        sf.verify(1, patchRequestedFor(urlEqualTo(COMPOSITE))
                .withRequestBody(matchingJsonPath("$.records[0].id", equalTo(Northwind.OPPORTUNITY_WORKED)))
                .withRequestBody(matchingJsonPath("$.records[0].SB_Sync_Status__c", equalTo("FAILED")))
                .withRequestBody(matchingJsonPath("$.records[0].SB_Sync_Message__c",
                        com.github.tomakehurst.wiremock.client.WireMock.containing("SKU-VALVE-020"))));
        assertThat(sf.findAll(patchRequestedFor(anyUrl()))).hasSize(1);
    }

    private static com.github.tomakehurst.wiremock.matching.StringValuePattern matchingUuid() {
        return com.github.tomakehurst.wiremock.client.WireMock.matching("[0-9a-f-]{36}");
    }

}
