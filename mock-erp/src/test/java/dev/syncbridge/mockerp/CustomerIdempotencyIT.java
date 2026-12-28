package dev.syncbridge.mockerp;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/** ERPAPI-01/02 with ERP-08 idempotency (docs/12 §3.1). Synthetic Northwind data only. */
class CustomerIdempotencyIT extends AbstractMockErpIT {

    static final JsonMapper JSON = JsonMapper.builder().build();
    static final String ACCOUNT = "001J000000NwTrAIAQ";
    static final String PATH = "/erp/v1/customers/by-external-ref/" + ACCOUNT;
    static final String BODY = """
            {"name":"Northwind Pumps Pvt Ltd","shippingAddress":{"street":"12 Harbour Road","city":"Pune",
             "state":"MH","postalCode":"411001","country":"IN"}}""";

    @Test
    void sameKeyTwiceReturnsTheStoredFirstResponseAndCreatesOneCustomer() throws Exception { // TS-026 (S1 part: ERPAPI-01 idempotent replay)
        UUID key = UUID.randomUUID();
        HttpResponse<String> first = send("PUT", PATH, BODY, key);
        HttpResponse<String> repeat = send("PUT", PATH, BODY, key);

        assertThat(first.statusCode()).isEqualTo(201);
        assertThat(first.body()).contains("\"id\":\"C-0000").contains("\"externalRef\":\"" + ACCOUNT + "\"");
        assertThat(repeat.statusCode()).isEqualTo(201);
        // jsonb storage may reorder keys; the replay must be the same JSON document
        assertThat(JSON.readTree(repeat.body())).isEqualTo(JSON.readTree(first.body()));
        assertThat(customerCount()).isEqualTo(1);
    }

    @Test
    void newKeyForAnExistingAccountReturns200WithTheSameCustomer() throws Exception {
        HttpResponse<String> created = send("PUT", PATH, BODY, UUID.randomUUID());
        HttpResponse<String> again = send("PUT", PATH, BODY, UUID.randomUUID());

        assertThat(created.statusCode()).isEqualTo(201);
        assertThat(again.statusCode()).isEqualTo(200);
        assertThat(id(again.body())).isEqualTo(id(created.body()));
        assertThat(customerCount()).isEqualTo(1);
    }

    @Test
    void sameKeyWithADifferentBodyIsRejectedWith422() throws Exception {
        UUID key = UUID.randomUUID();
        send("PUT", PATH, BODY, key);
        HttpResponse<String> reused = send("PUT", PATH, BODY.replace("Pune", "Mumbai"), key);

        assertThat(reused.statusCode()).isEqualTo(422);
        assertThat(reused.body()).contains("urn:mockerp:problem:idempotency-key-reused");
    }

    @Test
    void missingApiKeyIsRejectedWith401() throws Exception {
        HttpResponse<String> r = http.send(HttpRequest.newBuilder(URI.create("http://localhost:" + port
                + "/erp/v1/customers/C-000045")).GET().build(), HttpResponse.BodyHandlers.ofString());

        assertThat(r.statusCode()).isEqualTo(401);
        assertThat(r.body()).contains("urn:mockerp:problem:unauthenticated");
    }

    @Test
    void missingIdempotencyKeyOrInvalidBodyIsRejectedWith400() throws Exception {
        assertThat(send("PUT", PATH, BODY, null).statusCode()).isEqualTo(400);
        assertThat(send("PUT", PATH, "{\"name\":\"\"}", UUID.randomUUID()).statusCode()).isEqualTo(400);
        assertThat(send("PUT", "/erp/v1/customers/by-external-ref/not-an-id", BODY, UUID.randomUUID()).statusCode())
                .isEqualTo(400);
    }

    @Test
    void getReturnsTheCustomerWithItsVersionAsETagAnd404WhenUnknown() throws Exception {
        String id = id(send("PUT", PATH, BODY, UUID.randomUUID()).body());
        HttpResponse<String> found = send("GET", "/erp/v1/customers/" + id, null, null);

        assertThat(found.statusCode()).isEqualTo(200);
        assertThat(found.headers().firstValue("ETag")).contains("\"1\"");
        assertThat(send("GET", "/erp/v1/customers/C-999999", null, null).statusCode()).isEqualTo(404);
    }

    long customerCount() {
        return jdbc.sql("SELECT count(*) FROM erp.customer").query(Long.class).single();
    }

    static String id(String body) {
        int i = body.indexOf("\"id\":\"") + 6;
        return body.substring(i, body.indexOf('"', i));
    }
}
