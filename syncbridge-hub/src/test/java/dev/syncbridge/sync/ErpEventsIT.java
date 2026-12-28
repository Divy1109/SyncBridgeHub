package dev.syncbridge.sync;

import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.matchingJsonPath;
import static com.github.tomakehurst.wiremock.client.WireMock.patchRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** T-5.3: fulfilment status and master data from the ERP reach Salesforce (UC-05, UC-06). */
class ErpEventsIT extends AbstractErpEventIT {

    private static final String PRODUCT_UPSERT = "/services/data/v66.0/composite/sobjects/Product2/SB_ERP_Product_Id__c";
    private static final String PRICE_UPSERT =
            "/services/data/v66.0/composite/sobjects/PricebookEntry/SB_ERP_Price_Key__c";

    private long opportunityWrites(String status) {
        return sf.findAll(patchRequestedFor(urlEqualTo(COMPOSITE))
                .withRequestBody(matchingJsonPath("$.records[0].SB_ERP_Order_Status__c", equalTo(status)))).size();
    }

    @Test
    void fulfilmentPickingShippedDeliveredReachesSalesforce() { // TS-003, UC-05, FR-15
        for (String[] step : List.of(new String[] {"PICKING", "3"}, new String[] {"SHIPPED", "4"},
                new String[] {"DELIVERED", "5"})) {
            orderStatus(step[0], Long.parseLong(step[1]), T);
            pumpEventsUntil(() -> opportunityWrites(step[0]) == 1);
        }

        sf.verify(patchRequestedFor(urlEqualTo(COMPOSITE))
                .withRequestBody(matchingJsonPath("$.records[0].id", equalTo(OPPORTUNITY)))
                .withRequestBody(matchingJsonPath("$.records[0].SB_ERP_Order_Status__c", equalTo("DELIVERED"))));
        assertThat(jdbc.sql("""
                SELECT erp_id, erp_version, group_state #>> '{erp_status,erp,values,erp_order_status}' AS status
                  FROM sync.sync_record WHERE entity = 'opportunity' AND sf_id = :id""")
                .param("id", OPPORTUNITY).query().singleRow())
                .containsEntry("erp_id", ORDER).containsEntry("erp_version", 5L).containsEntry("status", "DELIVERED");
    }

    @Test
    void aStatusWriteAlsoRefreshesTheOpportunitysLastSyncTime() { // FC-45: SHIPPED left Last Synced At at the win
        orderStatus("SHIPPED", 4, T);
        pumpEventsUntil(() -> opportunityWrites("SHIPPED") == 1);

        sf.verify(patchRequestedFor(urlEqualTo(COMPOSITE))
                .withRequestBody(matchingJsonPath("$.records[0].SB_ERP_Order_Status__c", equalTo("SHIPPED")))
                .withRequestBody(matchingJsonPath("$.records[0].SB_Last_Synced_At__c")));
    }

    @Test
    void productAndPriceChangesUpsertProduct2AndPricebookEntry() { // TS-004, UC-06, FR-14
        publish(UUID.randomUUID(), 0, "ProductUpserted", "product:P-000101", "product", "P-000101", """
                {"productId":"P-000101","sku":"SKU-PUMP-100","name":"Centrifugal pump 100 (v2)","active":true,
                 "version":2,"occurredAt":"%s"}""".formatted(T));
        publish(UUID.randomUUID(), 0, "PriceChanged", "price:P-000101:INR", "price", "P-000101:INR", """
                {"productId":"P-000101","currency":"INR","listPriceMinor":1300000,"version":2,"occurredAt":"%s"}"""
                .formatted(T));

        pumpEventsUntil(() -> sf.findAll(patchRequestedFor(urlEqualTo(PRODUCT_UPSERT))).size() == 1
                && sf.findAll(patchRequestedFor(urlEqualTo(PRICE_UPSERT))).size() == 1);

        sf.verify(patchRequestedFor(urlEqualTo(PRODUCT_UPSERT)).withRequestBody(equalToJson("""
                {"allOrNone":false,"records":[{"attributes":{"type":"Product2"},"SB_ERP_Product_Id__c":"P-000101",
                 "ProductCode":"SKU-PUMP-100","Name":"Centrifugal pump 100 (v2)","IsActive":true}]}""")));
        // the first write of a price also creates the entry: product by external ID, standard pricebook
        sf.verify(patchRequestedFor(urlEqualTo(PRICE_UPSERT)).withRequestBody(equalToJson("""
                {"allOrNone":false,"records":[{"attributes":{"type":"PricebookEntry"},
                 "SB_ERP_Price_Key__c":"P-000101:INR","UnitPrice":13000.00,"IsActive":true,
                 "Product2":{"SB_ERP_Product_Id__c":"P-000101"},"Pricebook2Id":"01sJ0000000StdPbAAA"}]}""")));

        publish(UUID.randomUUID(), 0, "PriceChanged", "price:P-000101:INR", "price", "P-000101:INR", """
                {"productId":"P-000101","currency":"INR","listPriceMinor":1275050,"version":3,"occurredAt":"%s"}"""
                .formatted(T.plusSeconds(60)));
        pumpEventsUntil(() -> sf.findAll(patchRequestedFor(urlEqualTo(PRICE_UPSERT))).size() == 2);

        sf.verify(patchRequestedFor(urlEqualTo(PRICE_UPSERT)).withRequestBody(equalToJson("""
                {"allOrNone":false,"records":[{"attributes":{"type":"PricebookEntry"},
                 "SB_ERP_Price_Key__c":"P-000101:INR","UnitPrice":12750.50,"IsActive":true}]}""")));
    }
}
