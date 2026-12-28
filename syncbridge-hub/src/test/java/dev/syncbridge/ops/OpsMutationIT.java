package dev.syncbridge.ops;

import static org.assertj.core.api.Assertions.assertThat;

import dev.syncbridge.fixtures.AbstractOpsApiIT;
import dev.syncbridge.fixtures.TestDatabase;
import java.net.http.HttpResponse;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** docs/11 §2.2 and §2.5, TX-09: idempotent, audited mutations, shown with API-20 (pause and resume a flow). */
class OpsMutationIT extends AbstractOpsApiIT {

    private static final String PATH = "/api/v1/flows/sf-write/state";

    private long version() {
        return jdbc.sql("SELECT version FROM platform.flow_control WHERE flow_id = 'sf-write'").query(Long.class).single();
    }

    private String pause(long expectedVersion) {
        return "{\"state\":\"PAUSED\",\"reason\":\"ERP maintenance window 10:00-10:30\",\"expectedVersion\":"
                + expectedVersion + "}";
    }

    @Test // TS-018 part 1: the same key and request twice → the stored response, one change, one audit row
    void sameKeyTwiceReturnsTheStoredResponse() {
        String key = UUID.randomUUID().toString();
        long v = version();
        HttpResponse<String> first = send("PUT", PATH, token("sb-operator"), pause(v), actor(key));
        HttpResponse<String> again = send("PUT", PATH, token("sb-operator"), pause(v), actor(key));

        assertThat(first.statusCode()).isEqualTo(200);
        assertThat(first.body()).contains("\"state\":\"PAUSED\"");
        assertThat(again.statusCode()).isEqualTo(200);
        var json = tools.jackson.databind.json.JsonMapper.builder().build();
        assertThat(json.readTree(again.body())).isEqualTo(json.readTree(first.body())); // stored as jsonb: same document
        assertThat(version()).isEqualTo(v + 1);
        Map<String, Object> audit = jdbc.sql("""
                SELECT action, actor_type, actor_id, actor_name, actor_role, outcome, request_id::text AS request_id
                  FROM platform.audit_event WHERE target_type = 'flow'""").query().singleRow();
        assertThat(audit).containsEntry("action", "FLOW_PAUSED").containsEntry("actor_type", "USER")
                .containsEntry("actor_id", OPERATOR_ID).containsEntry("actor_name", OPERATOR_NAME)
                .containsEntry("actor_role", "SB_OPERATOR").containsEntry("outcome", "SUCCEEDED")
                .containsEntry("request_id", key);
    }

    @Test // TS-018 part 2: the same key for a different request → 422, nothing changes
    void sameKeyForAnotherRequestIsRefused() {
        String key = UUID.randomUUID().toString();
        long v = version();
        assertThat(send("PUT", PATH, token("sb-operator"), pause(v), actor(key)).statusCode()).isEqualTo(200);
        HttpResponse<String> other = send("PUT", PATH, token("sb-operator"),
                "{\"state\":\"RUNNING\",\"reason\":\"maintenance finished early\",\"expectedVersion\":" + (v + 1) + "}",
                actor(key));
        assertThat(other.statusCode()).isEqualTo(422);
        assertThat(other.body()).contains("\"code\":\"idempotency-key-reused\"");
        assertThat(version()).isEqualTo(v + 1);
    }

    @Test // docs/11 §2.9 request-in-progress: the key's row is held by a request that has not committed yet
    void keyHeldByARunningRequestIsRequestInProgress() throws Exception {
        String key = UUID.randomUUID().toString();
        try (Connection running = DriverManager.getConnection(TestDatabase.jdbcUrl(), TestDatabase.APP,
                TestDatabase.TEST_PASSWORD_APP)) {
            running.setAutoCommit(false);
            try (PreparedStatement s = running.prepareStatement("""
                    INSERT INTO platform.ops_command (principal, idempotency_key, endpoint, request_hash)
                    VALUES (?, ?::uuid, 'API-20 PUT /flows/sf-write/state', '\\x00')""")) {
                s.setString(1, "sb-operator/" + OPERATOR_ID);
                s.setString(2, key);
                s.executeUpdate();
            }
            HttpResponse<String> r = send("PUT", PATH, token("sb-operator"), pause(version()), actor(key));
            running.rollback();
            assertThat(r.statusCode()).isEqualTo(409);
            assertThat(r.body()).contains("\"code\":\"request-in-progress\"");
        }
    }

    @Test // docs/11 §2.5: a stale version is 409 with the current version, audited REJECTED, and stores nothing
    void staleVersionIsRejectedAuditedAndTheKeyStaysUsable() {
        String key = UUID.randomUUID().toString();
        long v = version();
        HttpResponse<String> stale = send("PUT", PATH, token("sb-operator"), pause(v - 1), actor(key));
        assertThat(stale.statusCode()).isEqualTo(409);
        assertThat(stale.body()).contains("\"code\":\"conflict-changed\"", "\"currentVersion\":" + v);
        assertThat(jdbc.sql("""
                SELECT outcome FROM platform.audit_event WHERE action = 'FLOW_STATE_CHANGE'""")
                .query(String.class).single()).isEqualTo("REJECTED");
        assertThat(send("PUT", PATH, token("sb-operator"), pause(v), actor(key)).statusCode()).isEqualTo(200);
    }

    @Test // API-20: the current state again is a no-op, audited NO_CHANGE
    void sameStateAgainIsANoOp() {
        long v = version();
        HttpResponse<String> r = send("PUT", PATH, token("sb-admin"),
                "{\"state\":\"RUNNING\",\"reason\":\"make sure it is running\",\"expectedVersion\":" + v + "}",
                actor(UUID.randomUUID().toString()));
        assertThat(r.statusCode()).isEqualTo(200);
        assertThat(version()).isEqualTo(v);
        assertThat(jdbc.sql("SELECT action FROM platform.audit_event").query(String.class).single())
                .isEqualTo("NO_CHANGE");
    }

    @Test // docs/11 §2.2 and §2.9: key and actor headers are required; an unknown flow is 404
    void mutationsNeedAKeyAndAnActor() {
        long v = version();
        String body = pause(v);
        Map<String, String> noKey = new HashMap<>(actor("x"));
        noKey.remove("Idempotency-Key");
        assertThat(send("PUT", PATH, token("sb-operator"), body, noKey).body())
                .contains("\"code\":\"idempotency-key-missing\"");
        assertThat(send("PUT", PATH, token("sb-operator"), body, Map.of("Idempotency-Key", UUID.randomUUID().toString()))
                .body()).contains("\"code\":\"actor-missing\"");
        Map<String, String> badActor = new HashMap<>(actor(UUID.randomUUID().toString()));
        badActor.put("X-SB-Actor-Id", "not-a-user-id");
        assertThat(send("PUT", PATH, token("sb-operator"), body, badActor).statusCode()).isEqualTo(400);
        assertThat(send("PUT", "/api/v1/flows/no-such-flow/state", token("sb-operator"), body,
                actor(UUID.randomUUID().toString())).statusCode()).isEqualTo(404);
        assertThat(send("PUT", PATH, token("sb-operator"), "{\"state\":\"PAUSED\",\"reason\":\"short\"}",
                actor(UUID.randomUUID().toString())).body()).contains("\"code\":\"validation-failed\"");
        assertThat(version()).isEqualTo(v);
    }
}
