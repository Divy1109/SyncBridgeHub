package dev.syncbridge.ops;

import static org.assertj.core.api.Assertions.assertThat;

import dev.syncbridge.fixtures.AbstractOpsApiIT;
import dev.syncbridge.fixtures.OpsTokens;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

class ConsoleAccessIT extends AbstractOpsApiIT {
    private static final String SERVICE = "syncbridge-console-governor";
    private static final String PERMIT = "/internal/console/permit";

    @DynamicPropertySource
    static void console(DynamicPropertyRegistry r) {
        r.add("syncbridge.environment", () -> "local");
        r.add("syncbridge.ops-api.console-issuer.public-key-pem", () -> OpsTokens.publicPem(OpsTokens.STRANGER));
    }

    private String sign(String subject, String audience) {
        return OpsTokens.signed(OpsTokens.STRANGER, OpsTokens.claims(subject, clock.instant())
                .issuer("syncbridge-console").audience(audience).claim("actor", OPERATOR_ID)
                .claim("name", OPERATOR_NAME).build());
    }

    @Test // CTS-051: no interchange of issuers, actor headers or service audiences
    void consoleAuthorityCannotBeSubstitutedAndAuditRetainsIssuer() {
        var headers = actor(UUID.randomUUID().toString());
        for (String role : new String[]{"sb-viewer", "sb-operator", "sb-admin"}) {
            var result = api.get("/api/v1/status", sign(role, OpsTokens.AUDIENCE), headers);
            assertThat(result.statusCode()).isEqualTo(200);
            assertThat(result.body()).contains("commandRetrySeconds", "settleSeconds");
        }
        String ops = sign("sb-operator", OpsTokens.AUDIENCE);
        var claims = OpsTokens.claims("sb-admin", clock.instant()).issuer("syncbridge-console")
                .claim("actor", OPERATOR_ID).claim("name", OPERATOR_NAME);
        assertThat(api.get("/api/v1/flows", OpsTokens.signed(OpsTokens.CURRENT, claims.build()), headers)
                .statusCode()).isEqualTo(401);
        var expired = OpsTokens.claims("sb-admin", clock.instant().minusSeconds(121)).issuer("syncbridge-console")
                .claim("actor", OPERATOR_ID).claim("name", OPERATOR_NAME);
        assertThat(api.get("/api/v1/flows", OpsTokens.signed(OpsTokens.STRANGER, expired.build()), headers)
                .statusCode()).isEqualTo(401);
        assertThat(get("/api/v1/flows", ops).statusCode()).isEqualTo(401);
        assertThat(api.get("/api/v1/flows", sign("console-service", SERVICE), headers).statusCode()).isEqualTo(401);
        assertThat(api.get("/api/v1/flows", sign("sb-admin", SERVICE), headers).statusCode()).isEqualTo(401);
        assertThat(send("POST", PERMIT, ops, "{}", headers).statusCode()).isEqualTo(401);
        assertThat(send("PUT", "/api/v1/flows/sf-write/state", ops, """
                {"state":"PAUSED","reason":"operator maintenance","expectedVersion":0}""", headers).statusCode()).isEqualTo(200);
        assertThat(jdbc.sql("SELECT issuer FROM platform.audit_event WHERE actor_id=:actor")
                .param("actor", OPERATOR_ID).query(String.class).single()).isEqualTo("syncbridge-console");
    }

    @Test // CTS-039, CTS-052: neither replay nor restart resets allowance
    void duplicatePermitAndFeedbackAreRejectedAndRollingLimitIsEnforced() {
        String service = sign("console-service", SERVICE);
        String id = UUID.randomUUID().toString();
        String request = """
                {"orgId":"%s","operation":"ROLE","requestId":"%s"}""".formatted(OpsTokens.ORG_ID, id);
        assertThat(send("POST", PERMIT, service, request, Map.of()).body()).contains("999");
        assertThat(send("POST", PERMIT, service, request, Map.of()).statusCode()).isEqualTo(429);
        String feedback = """
                {"orgId":"%s","requestId":"%s","status":200,"limited":false,"usage":"api-usage=10/100000"}"""
                .formatted(OpsTokens.ORG_ID, id);
        String path = "/internal/console/feedback";
        assertThat(send("POST", path, service, feedback, Map.of()).statusCode()).isEqualTo(204);
        assertThat(send("POST", path, service, feedback, Map.of()).statusCode()).isEqualTo(409);
        jdbc.sql("""
                INSERT INTO salesforce.console_charge (org_id, request_id)
                SELECT :org, gen_random_uuid() FROM generate_series(1,999)""").param("org", OpsTokens.ORG_ID).update();
        String next = request.replace(id, UUID.randomUUID().toString());
        assertThat(send("POST", PERMIT, service, next, Map.of()).statusCode()).isEqualTo(429);
        jdbc.sql("UPDATE salesforce.console_charge SET charged_at=now()-interval '25 hours'").update();
        assertThat(send("POST", PERMIT, service, next, Map.of()).body()).contains("999");
    }

    @Test // CTS-051, docs/13 §2 TX-10: a permit waiting for a REPAIR token holds no transaction, lock or charge row lock
    void aPermitWaitingForTheGovernorHasAlreadyCommittedItsChargeAndHoldsNoLock() throws Exception {
        String service = sign("console-service", SERVICE);
        jdbc.sql("DELETE FROM salesforce.console_charge").update();
        Map<String, Object> before = jdbc.sql("SELECT tokens, refill_per_second FROM salesforce.api_budget WHERE lane='REPAIR'")
                .query().singleRow();
        try {
            // One token arrives after about 1.4 s, inside the 2 s acquire wait: the permit must wait, then succeed.
            jdbc.sql("UPDATE salesforce.api_budget SET tokens=0, refill_per_second=0.7, updated_at=now() WHERE lane='REPAIR'")
                    .update();
            UUID waiting = UUID.randomUUID();
            var permit = java.util.concurrent.CompletableFuture.supplyAsync(() -> send("POST", PERMIT, service, """
                    {"orgId":"%s","operation":"QUERY","requestId":"%s"}""".formatted(OpsTokens.ORG_ID, waiting), Map.of()));

            org.awaitility.Awaitility.await("the charge commits before the governor wait")
                    .atMost(java.time.Duration.ofMillis(700)).pollInterval(java.time.Duration.ofMillis(25))
                    .until(() -> jdbc.sql("SELECT count(*) FROM salesforce.console_charge WHERE request_id=:r")
                            .param("r", waiting).query(Integer.class).single() == 1);
            assertThat(permit.isDone()).as("still waiting for its token").isFalse();
            assertThat(permit.get(5, java.util.concurrent.TimeUnit.SECONDS).statusCode()).isEqualTo(200);
        } finally {
            jdbc.sql("UPDATE salesforce.api_budget SET tokens=:t, refill_per_second=:r, updated_at=now() WHERE lane='REPAIR'")
                    .param("t", before.get("tokens")).param("r", before.get("refill_per_second")).update();
        }
    }

    @Test // CTS-051, C05 §6: a permit the governor refuses returns its console charge
    void aPermitRefusedByTheGovernorLeavesNoConsoleCharge() {
        String service = sign("console-service", SERVICE);
        Map<String, Object> before = jdbc.sql("SELECT tokens, refill_per_second FROM salesforce.api_budget WHERE lane='REPAIR'")
                .query().singleRow();
        try {
            jdbc.sql("UPDATE salesforce.api_budget SET tokens=0, refill_per_second=0, updated_at=now() WHERE lane='REPAIR'")
                    .update();
            UUID refused = UUID.randomUUID();
            assertThat(send("POST", PERMIT, service, """
                    {"orgId":"%s","operation":"QUERY","requestId":"%s"}""".formatted(OpsTokens.ORG_ID, refused), Map.of())
                    .statusCode()).isEqualTo(429);
            assertThat(jdbc.sql("SELECT count(*) FROM salesforce.console_charge WHERE request_id=:r")
                    .param("r", refused).query(Integer.class).single()).isZero();
        } finally {
            jdbc.sql("UPDATE salesforce.api_budget SET tokens=:t, refill_per_second=:r, updated_at=now() WHERE lane='REPAIR'")
                    .param("t", before.get("tokens")).param("r", before.get("refill_per_second")).update();
        }
    }
}
