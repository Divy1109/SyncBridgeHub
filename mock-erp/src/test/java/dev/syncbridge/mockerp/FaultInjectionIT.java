package dev.syncbridge.mockerp;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** ERP-10 fault rules through ERPADM-01..03 (FR-41). */
class FaultInjectionIT extends AbstractMockErpIT {

    static final String PATH = CustomerIdempotencyIT.PATH;
    static final String BODY = CustomerIdempotencyIT.BODY;

    // CTS-026, CTS-055: an operator must never clear an unrelated fault.
    @Test
    void targetedDisarmPreservesOtherRulesAndEventReadsAreBounded() throws Exception {
        addRule("""
                {"endpointPattern":"/customers/*","faultType":"HTTP_429"}""");
        var created = send("POST", "/erp/admin/faults", """
                {"endpointPattern":"/orders","faultType":"HTTP_503","ttlSeconds":60}""", null);
        String id = new tools.jackson.databind.json.JsonMapper().readTree(created.body()).get("id").asString();
        String path = "/erp/admin/faults/" + id;
        assertThat(send("DELETE", path, null, null).statusCode()).isEqualTo(204);
        assertThat(send("DELETE", path, null, null).statusCode()).isEqualTo(204);
        assertThat(send("GET", "/erp/admin/faults", null, null).body()).contains("HTTP_429").doesNotContain(id);
        assertThat(send("GET", "/erp/admin/stock", null, null).body()).contains("onHand", "reserved", "updatedAt");
        assertThat(send("GET", "/erp/admin/events?limit=101", null, null).statusCode()).isEqualTo(400);
        assertThat(send("GET", "/erp/admin/events?limit=1", null, null).body()).contains("items").doesNotContain("payload");
    }

    @Test
    void http503RuleFailsTheCallOnceWithoutDoingTheWorkThenTheRetrySucceeds() throws Exception {
        addRule("""
                {"endpointPattern":"/customers/**","httpMethod":"PUT","faultType":"HTTP_503","remainingCount":1}""");
        UUID key = UUID.randomUUID();

        HttpResponse<String> failed = send("PUT", PATH, BODY, key);
        assertThat(failed.statusCode()).isEqualTo(503);
        assertThat(customerCount()).isZero();

        HttpResponse<String> retried = send("PUT", PATH, BODY, key);
        assertThat(retried.statusCode()).isEqualTo(201);
        assertThat(customerCount()).isEqualTo(1);
    }

    @Test
    void commitThenDropCommitsTheWorkAndTheRetryWithTheSameKeyGetsTheStoredResponse() throws Exception { // FC-33 building block (ERP side), TS-026
        addRule("""
                {"endpointPattern":"/customers/**","httpMethod":"PUT","faultType":"COMMIT_THEN_DROP","remainingCount":1}""");
        UUID key = UUID.randomUUID();

        assertThatThrownBy(() -> send("PUT", PATH, BODY, key, Duration.ofMillis(500)))
                .isInstanceOf(HttpTimeoutException.class);
        assertThat(customerCount()).isEqualTo(1);

        HttpResponse<String> retried = send("PUT", PATH, BODY, key);
        assertThat(retried.statusCode()).isEqualTo(201);
        assertThat(customerCount()).isEqualTo(1);
    }

    @Test
    void seededProbabilisticRuleFiresTheSameWayOnEveryRun() throws Exception {
        List<Integer> first = statusesWithSeed(42L);
        List<Integer> second = statusesWithSeed(42L);

        assertThat(first).isEqualTo(second).contains(500).contains(404);
    }

    @Test
    void adminListsAndClearsRules() throws Exception {
        addRule("""
                {"endpointPattern":"/customers/*","faultType":"HTTP_429"}""");
        HttpResponse<String> limited = send("GET", "/erp/v1/customers/C-000001", null, null);
        assertThat(limited.statusCode()).isEqualTo(429);
        assertThat(limited.headers().firstValue("Retry-After")).contains("1");

        assertThat(send("GET", "/erp/admin/faults", null, null).body()).contains("HTTP_429");
        assertThat(send("DELETE", "/erp/admin/faults", null, null).statusCode()).isEqualTo(204);
        assertThat(send("GET", "/erp/v1/customers/C-000001", null, null).statusCode()).isEqualTo(404);
    }

    private List<Integer> statusesWithSeed(long seed) throws Exception {
        send("DELETE", "/erp/admin/faults", null, null);
        addRule("""
                {"endpointPattern":"/customers/*","httpMethod":"GET","faultType":"HTTP_500","probability":0.5,"seed":%d}"""
                .formatted(seed));
        List<Integer> statuses = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            statuses.add(send("GET", "/erp/v1/customers/C-000001", null, null).statusCode());
        }
        return statuses;
    }

    private void addRule(String json) throws Exception {
        assertThat(send("POST", "/erp/admin/faults", json, null).statusCode()).isEqualTo(201);
    }

    private long customerCount() {
        return jdbc.sql("SELECT count(*) FROM erp.customer").query(Long.class).single();
    }
}
