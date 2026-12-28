package dev.syncbridge.ops;

import static org.assertj.core.api.Assertions.assertThat;

import dev.syncbridge.fixtures.AbstractOpsApiIT;
import dev.syncbridge.fixtures.DbFingerprint;
import dev.syncbridge.fixtures.OpsApi;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** The recovery mutations of docs/11 §4 over HTTP, with their dry runs (T-6.4). */
class OpsRecoveryIT extends AbstractOpsApiIT {

    private static final String CORR = "0193b8e2-7c41-7a10-9a8e-2f4c5d6e7f80";
    private static final UUID RECORD = UUID.fromString("0193b8e2-8a00-7c00-9000-00000000a001");
    private static final UUID CONFLICT = UUID.fromString("0193b8f2-0000-7000-8000-00000000cc01");
    private static final UUID DLQ = UUID.fromString("0193b8f2-0000-7000-8000-00000000dd01");
    private static final UUID COMMAND = UUID.fromString("0193b8f2-0000-7000-8000-00000000c0c0");
    private static final UUID RUN = UUID.fromString("0193b7a1-0000-7000-8000-000000000001");
    private static final UUID DIFF_RELEASE = UUID.fromString("0193b7a1-0000-7000-8000-0000000000d1");
    private static final UUID DIFF_OPEN = UUID.fromString("0193b7a1-0000-7000-8000-0000000000d2");
    private static final String ACCOUNT = "001J000000NwTrAIAQ";
    private static final String REASON = "\"reason\":\"Customer confirmed the change by phone\"";

    private long quarantined1;
    private long quarantined2;

    @BeforeEach
    void seed() {
        jdbc.sql("""
                INSERT INTO sync.sync_record (id, entity, sf_id, erp_id, status, group_state, version, last_synced_at,
                       last_correlation_id)
                VALUES (:id, 'account', :sf, 'C-000045', 'ACTIVE', CAST(:g AS jsonb), 7, now(), CAST(:c AS uuid))""")
                .param("id", RECORD).param("sf", ACCOUNT).param("c", CORR).param("g", """
                        {"shipping_address": {"baseHash": "b0", "base": {"street": "14 Harbour Road", "city": "Pune",
                          "postal_code": "411001", "country": "IN"},
                         "sf": {"hash": "s1", "values": {"street": "22 Mill Lane", "city": "Pune",
                          "postal_code": "411001", "country": "IN"}},
                         "erp": {"hash": "e1", "values": {"street": "7 Station Road", "city": "Pune",
                          "postal_code": "411001", "country": "IN"}}}}""")
                .update();
        String inbox = """
                INSERT INTO messaging.inbox_event (source, event_id, channel, entity, entity_id, event_type, payload,
                       payload_hash, correlation_id, status, attempts, last_error_code)
                VALUES ('SF_CDC', :e, '/data/AccountChangeEvent', 'account', :id, 'UPDATE', '{}', '\\x00',
                        CAST(:c AS uuid), 'QUARANTINED', 5, 'SF_VALIDATION') RETURNING id""";
        quarantined1 = jdbc.sql(inbox).param("e", "cdc-q1").param("id", ACCOUNT).param("c", CORR).query(Long.class)
                .single();
        quarantined2 = jdbc.sql(inbox).param("e", "cdc-q2").param("id", ACCOUNT).param("c", CORR).query(Long.class)
                .single();
        jdbc.sql("""
                INSERT INTO sync.conflict_case (id, case_type, sync_record_id, entity, field_group, base_values,
                       sf_values, erp_values, strategy_applied, correlation_id)
                VALUES (:id, 'FIELD_CONFLICT', :r, 'account', 'shipping_address',
                        '{"street":"14 Harbour Road"}', '{"street":"22 Mill Lane"}', '{"street":"7 Station Road"}',
                        'MANUAL_REVIEW', CAST(:c AS uuid))""")
                .param("id", CONFLICT).param("r", RECORD).param("c", CORR).update();
        jdbc.sql("""
                INSERT INTO messaging.dlq_message (id, queue_name, sqs_message_id, message_group_id, message_type,
                       command_id, body, last_failure_code, correlation_id)
                VALUES (:id, 'syncbridge-erp-commands-dlq.fifo', 'm-1', 'customer:C-000045', 'UpsertCustomerAddress',
                        :cmd, CAST(:b AS jsonb), 'ERP_VALIDATION', CAST(:c AS uuid))""")
                .param("id", DLQ).param("cmd", COMMAND).param("c", CORR).param("b", """
                        {"type":"UpsertCustomerAddress","aggregate":{"type":"customer","id":"C-000045"},
                         "payload":{"customerId":"C-000045","street":"7 Station Road"}}""").update();
        jdbc.sql("""
                INSERT INTO recon.reconciliation_run (id, trigger, scope, status, diffs_found, requested_by,
                       correlation_id, completed_at)
                VALUES (:id, 'SCHEDULED', ARRAY['opportunity'], 'COMPLETED', 2, 'system', gen_random_uuid(), now())""")
                .param("id", RUN).update();
        String diff = """
                INSERT INTO recon.reconciliation_diff (id, run_id, entity, sf_id, erp_id, diff_type, repair_action)
                VALUES (:id, :run, 'opportunity', :sf, :erp, 'ORPHAN_RESERVATION', 'RELEASE_RESERVATION')""";
        jdbc.sql(diff).param("id", DIFF_RELEASE).param("run", RUN).param("sf", "006J000000NwTrAIAV")
                .param("erp", "SO-000123").update();
        jdbc.sql(diff).param("id", DIFF_OPEN).param("run", RUN).param("sf", "006J000000NwTsBIAV")
                .param("erp", "SO-000124").update();
    }

    @Test // TS-025 (FR-38): retry and skip reach their states, skip queues a resync, one audit row each
    void inboxRetryAndSkipReachTheirStatesAndSkipQueuesAResync() {
        HttpResponse<String> retry = post("/api/v1/inbox-events/" + quarantined1 + "/retry", "{" + REASON + "}");
        assertThat(retry.statusCode()).as(retry.body()).isEqualTo(200);
        assertThat(OpsApi.json(retry.body()).path("status").asString()).isEqualTo("RECEIVED");
        assertThat(inbox(quarantined1)).containsEntry("status", "RECEIVED").containsEntry("attempts", 0);

        HttpResponse<String> skip = post("/api/v1/inbox-events/" + quarantined2 + "/skip", "{" + REASON + "}");
        assertThat(skip.statusCode()).as(skip.body()).isEqualTo(200);
        JsonNode body = OpsApi.json(skip.body());
        assertThat(body.path("status").asString()).isEqualTo("SKIPPED");
        assertThat(body.path("warning").asString()).startsWith("Later events for this record will now be applied");
        long resync = body.path("resync").path("inboxEventId").asLong();
        assertThat(inbox(resync)).containsEntry("source", "HUB_COMMAND").containsEntry("event_type", "RESYNC")
                .containsEntry("status", "NEEDS_FETCH").containsEntry("entity_id", ACCOUNT);

        assertThat(audits("INBOX_EVENT_RETRIED")).isEqualTo(1);
        assertThat(audits("INBOX_EVENT_SKIPPED")).isEqualTo(1);
        assertThat(audits("RECORD_RESYNC_REQUESTED")).as("the resync the skip queued").isEqualTo(1);
    }

    @Test // TS-025 (FR-38, UC-13): a resync is a NEEDS_FETCH inbox row behind the key's blocking event
    void recordResyncQueuesARefetchBehindTheQuarantinedEvent() {
        HttpResponse<String> r = post("/api/v1/sync-records/" + RECORD + "/resync",
                "{\"direction\":\"SF_TO_ERP\"," + REASON + "}");
        assertThat(r.statusCode()).as(r.body()).isEqualTo(202);
        JsonNode body = OpsApi.json(r.body());
        assertThat(body.path("status").asString()).isEqualTo("NEEDS_FETCH");
        assertThat(body.path("blockedBy").asLong()).as("the oldest quarantined event of the key").isEqualTo(quarantined1);
        assertThat(inbox(body.path("inboxEventId").asLong())).containsEntry("event_type", "RESYNC");
        assertThat(audits("RECORD_RESYNC_REQUESTED")).isEqualTo(1);

        HttpResponse<String> erp = post("/api/v1/sync-records/" + RECORD + "/resync",
                "{\"direction\":\"ERP_TO_SF\"," + REASON + "}");
        assertThat(erp.statusCode()).isEqualTo(409);
        assertThat(OpsApi.json(erp.body()).path("code").asString()).isEqualTo("invalid-state");
        assertThat(jdbc.sql("SELECT outcome FROM platform.audit_event WHERE action = 'RECORD_RESYNC_REQUESTED' "
                + "ORDER BY id DESC LIMIT 1").query(String.class).single()).isEqualTo("REJECTED");
    }

    @Test // TS-025 (FR-38, UC-10): an operator backfill is PENDING; a second for the entity is already-running
    void operatorBackfillIsPendingAndASecondIsAlreadyRunning() {
        String body = "{\"entity\":\"account\",\"windowStart\":\"2026-12-08T00:00:00Z\","
                + "\"windowEnd\":\"2026-12-12T09:00:00Z\"," + REASON + "}";
        HttpResponse<String> first = post("/api/v1/backfills", body);
        assertThat(first.statusCode()).as(first.body()).isEqualTo(202);
        JsonNode run = OpsApi.json(first.body());
        assertThat(run.path("status").asString()).isEqualTo("PENDING");
        assertThat(first.headers().firstValue("Location")).hasValue("/api/v1/backfills/" + run.path("id").asString());
        assertThat(jdbc.sql("SELECT trigger FROM ingest.backfill_run").query(String.class).single())
                .isEqualTo("OPERATOR");
        assertThat(audits("BACKFILL_REQUESTED")).isEqualTo(1);

        HttpResponse<String> second = post("/api/v1/backfills", body);
        assertThat(second.statusCode()).isEqualTo(409);
        assertThat(OpsApi.json(second.body()).path("code").asString()).isEqualTo("already-running");

        HttpResponse<String> future = post("/api/v1/backfills", body.replace("2026-12-12T09:00:00Z",
                "2026-12-31T00:00:00Z"));
        assertThat(future.statusCode()).as("windowEnd after now").isEqualTo(400);
    }

    @Test // TS-015 (FR-36): every mutation writes an audit row with role, actor and reason
    void everyMutationAuditsRoleActorAndReason() {
        assertThat(post("/api/v1/inbox-events/" + quarantined1 + "/retry", "{" + REASON + "}").statusCode())
                .isEqualTo(200);
        assertThat(post("/api/v1/conflicts/" + CONFLICT + "/resolution",
                "{\"resolution\":\"TAKE_ERP\",\"expectedVersion\":0," + REASON + "}").statusCode()).isEqualTo(200);
        assertThat(post("/api/v1/reconciliation-diffs/" + DIFF_OPEN + "/dismissal", "{" + REASON + "}")
                .statusCode()).isEqualTo(200);
        assertThat(admin("POST", "/api/v1/dlq-messages/" + DLQ + "/discard", "{" + REASON + "}").statusCode())
                .isEqualTo(200);
        assertThat(admin("PUT", "/api/v1/governor/share", "{\"sharePercent\":40,\"expectedVersion\":0," + REASON
                + "}").statusCode()).isEqualTo(200);
        assertThat(post("/api/v1/reconciliation-diffs/" + DIFF_RELEASE + "/repair", "{" + REASON + "}")
                .statusCode()).as("rejected: no v1 repair").isEqualTo(409);

        List<Map<String, Object>> rows = jdbc.sql("""
                SELECT action, actor_type, actor_id, actor_role, reason, outcome FROM platform.audit_event
                 WHERE actor_type = 'USER' ORDER BY id""").query().listOfRows();
        assertThat(rows).extracting(r -> r.get("action")).contains("INBOX_EVENT_RETRIED", "CONFLICT_RESOLVED",
                "DIFF_DISMISSED", "DLQ_DISCARDED", "GOVERNOR_SHARE_CHANGED", "DIFF_REPAIR_REQUESTED");
        assertThat(rows).allSatisfy(r -> {
            assertThat(r.get("actor_id")).isEqualTo(OPERATOR_ID);
            assertThat(r.get("actor_role")).isIn("SB_OPERATOR", "SB_ADMIN");
            assertThat((String) r.get("reason")).isEqualTo("Customer confirmed the change by phone");
        });
        assertThat(rows).filteredOn(r -> r.get("action").equals("DIFF_REPAIR_REQUESTED"))
                .extracting(r -> r.get("outcome")).containsExactly("REJECTED");
    }

    @Test // TS-028 (FR-44): each dry run previews the real call's outcome and writes nothing
    void dryRunsPreviewTheRealOutcomeAndWriteNothing() {
        record Case(String path, String dryBody, String realBody, int realStatus) {
        }
        List<Case> cases = List.of(
                new Case("/api/v1/inbox-events/" + quarantined1 + "/retry", "", "{" + REASON + "}", 200),
                new Case("/api/v1/inbox-events/" + quarantined1 + "/retry", "", "{" + REASON + "}", 409),
                new Case("/api/v1/inbox-events/" + quarantined2 + "/skip", "", "{" + REASON + "}", 200),
                new Case("/api/v1/sync-records/" + RECORD + "/resync", "{\"direction\":\"SF_TO_ERP\"}",
                        "{\"direction\":\"SF_TO_ERP\"," + REASON + "}", 202),
                new Case("/api/v1/sync-records/" + RECORD + "/resync", "{\"direction\":\"ERP_TO_SF\"}",
                        "{\"direction\":\"ERP_TO_SF\"," + REASON + "}", 409),
                new Case("/api/v1/dlq-messages/" + DLQ + "/replay", "", "{" + REASON + "}", 202),
                new Case("/api/v1/dlq-messages/" + DLQ + "/discard", "", "{" + REASON + "}", 409),
                new Case("/api/v1/conflicts/" + CONFLICT + "/resolution",
                        "{\"resolution\":\"TAKE_ERP\",\"expectedVersion\":3}",
                        "{\"resolution\":\"TAKE_ERP\",\"expectedVersion\":3," + REASON + "}", 409),
                new Case("/api/v1/conflicts/" + CONFLICT + "/resolution",
                        "{\"resolution\":\"TAKE_ERP\",\"expectedVersion\":0}",
                        "{\"resolution\":\"TAKE_ERP\",\"expectedVersion\":0," + REASON + "}", 200),
                new Case("/api/v1/reconciliation-diffs/" + DIFF_RELEASE + "/repair", "", "{" + REASON + "}", 409));
        for (Case c : cases) {
            Map<String, String> before = DbFingerprint.take();
            HttpResponse<String> dry = api.send("POST", c.path() + "?dryRun=true", token("sb-admin"), c.dryBody(),
                    Map.of());
            assertThat(DbFingerprint.take()).as("dry run of %s wrote nothing", c.path()).isEqualTo(before);
            assertThat(dry.statusCode()).as(dry.body()).isEqualTo(200);
            JsonNode preview = OpsApi.json(dry.body());
            assertThat(preview.path("dryRun").asBoolean()).isTrue();
            boolean allowed = preview.path("allowed").asBoolean();
            if (allowed) {
                assertThat(preview.path("effects").size()).as(c.path()).isPositive();
                assertThat(preview.path("risk").asString()).isIn("NONE", "IDEMPOTENT_REPLAY", "MAY_LEAVE_DRIFT");
            } else {
                assertThat(preview.path("blockedBy").path("code").asString()).isNotBlank();
            }

            HttpResponse<String> real = admin("POST", c.path(), c.realBody());
            assertThat(real.statusCode()).as("%s → %s", c.path(), real.body()).isEqualTo(c.realStatus());
            assertThat(allowed).as("the preview of %s matches the real call", c.path()).isEqualTo(real.statusCode() < 300);
            if (!allowed) {
                assertThat(OpsApi.json(real.body()).path("code").asString())
                        .isEqualTo(preview.path("blockedBy").path("code").asString());
            }
        }
        JsonNode skip = OpsApi.json(api.send("POST", "/api/v1/inbox-events/" + quarantined2 + "/skip?dryRun=true",
                token("sb-operator"), "", Map.of()).body());
        assertThat(skip.path("blockedBy").path("code").asString()).as("already skipped").isEqualTo("invalid-state");
        assertThat(api.send("POST", "/api/v1/dlq-messages/" + DLQ + "/replay?dryRun=true", token("sb-viewer"), "",
                Map.of()).statusCode()).as("same roles as the real call").isEqualTo(403);
    }

    @Test // docs/11 §4 API-25 and API-35: admin changes with version checks
    void adminChangesApplyWithVersionChecks() {
        assertThat(api.read("/api/v1/governor", "sb-viewer").has("version")).as("admins only").isFalse();
        assertThat(api.read("/api/v1/governor", "sb-admin").path("version").asLong()).isZero();
        HttpResponse<String> share = admin("PUT", "/api/v1/governor/share",
                "{\"sharePercent\":40,\"expectedVersion\":0," + REASON + "}");
        assertThat(share.statusCode()).as(share.body()).isEqualTo(200);
        assertThat(OpsApi.json(share.body()).path("version").asLong()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT share_percent FROM salesforce.api_budget WHERE lane = 'GLOBAL'").query(Integer.class)
                .single()).isEqualTo(40);
        assertThat(admin("PUT", "/api/v1/governor/share", "{\"sharePercent\":30,\"expectedVersion\":0," + REASON
                + "}").statusCode()).as("stale version").isEqualTo(409);
        assertThat(send("PUT", "/api/v1/governor/share", token("sb-operator"), "{\"sharePercent\":30,"
                + "\"expectedVersion\":1," + REASON + "}", actor(UUID.randomUUID().toString())).statusCode())
                .as("SB_ADMIN only").isEqualTo(403);

        long v = jdbc.sql("SELECT version FROM sync.field_policy WHERE entity = 'account' AND field_group = "
                + "'shipping_address'").query(Long.class).single();
        String policy = "{\"strategy\":\"SOURCE_OF_TRUTH\",\"sourceOfTruth\":\"ERP\",\"direction\":\"ERP_TO_SF\","
                + "\"skewToleranceMs\":2000,\"enabled\":true,\"expectedVersion\":%d," + REASON + "}";
        HttpResponse<String> changed = admin("PUT", "/api/v1/field-policies/account/shipping_address",
                policy.formatted(v));
        assertThat(changed.statusCode()).as(changed.body()).isEqualTo(200);
        assertThat(OpsApi.json(changed.body()).path("strategy").asString()).isEqualTo("SOURCE_OF_TRUTH");
        assertThat(audits("POLICY_CHANGED")).isEqualTo(1);
        assertThat(admin("PUT", "/api/v1/field-policies/account/shipping_address", policy.formatted(v)).statusCode())
                .as("stale version").isEqualTo(409);
        assertThat(admin("PUT", "/api/v1/field-policies/account/nope", policy.formatted(v)).statusCode())
                .isEqualTo(404);
    }

    @Test // docs/11 §2.5, §2.9; docs/14 §8 API3: bodies are checked before any action
    void badBodiesAndHeadersAreRefusedBeforeTheAction() {
        String path = "/api/v1/inbox-events/" + quarantined1 + "/retry";
        HttpResponse<String> unknown = post(path, "{" + REASON + ",\"status\":\"PROCESSED\"}");
        assertThat(unknown.statusCode()).isEqualTo(400);
        assertThat(OpsApi.json(unknown.body()).path("errors").get(0).path("field").asString()).isEqualTo("status");
        HttpResponse<String> shortReason = post(path, "{\"reason\":\"too short\"}");
        assertThat(OpsApi.json(shortReason.body()).path("code").asString()).isEqualTo("validation-failed");
        assertThat(OpsApi.json(post(path, "{not json").body()).path("code").asString()).isEqualTo("malformed-json");
        HttpResponse<String> noKey = send("POST", path, token("sb-operator"), "{" + REASON + "}",
                Map.of("X-SB-Actor-Id", OPERATOR_ID, "X-SB-Actor-Name", OPERATOR_NAME));
        assertThat(OpsApi.json(noKey.body()).path("code").asString()).isEqualTo("idempotency-key-missing");
        assertThat(inbox(quarantined1)).containsEntry("status", "QUARANTINED");
        assertThat(jdbc.sql("SELECT count(*) FROM platform.audit_event").query(Long.class).single())
                .as("refused before the action: not audited").isZero();
    }

    @Test // docs/11 API-26: a run is accepted with Location; one RUNNING run makes another already-running
    void reconciliationRunRequestsAreSingle() {
        jdbc.sql("""
                INSERT INTO recon.reconciliation_run (id, trigger, scope, status, requested_by, correlation_id)
                VALUES (gen_random_uuid(), 'SCHEDULED', ARRAY['account'], 'RUNNING', 'system', gen_random_uuid())""")
                .update();
        HttpResponse<String> busy = post("/api/v1/reconciliation-runs", "{\"scope\":[\"account\"]," + REASON + "}");
        assertThat(busy.statusCode()).as(busy.body()).isEqualTo(409);
        assertThat(OpsApi.json(busy.body()).path("code").asString()).isEqualTo("already-running");
        assertThat(audits("RECONCILIATION_REQUESTED")).as("the refusal is audited").isEqualTo(1);
        assertThat(post("/api/v1/reconciliation-runs", "{\"scope\":[\"invoice\"]," + REASON + "}").statusCode())
                .isEqualTo(400);

        jdbc.sql("UPDATE recon.reconciliation_run SET status = 'FAILED', completed_at = now() WHERE status = 'RUNNING'")
                .update();
        HttpResponse<String> accepted = post("/api/v1/reconciliation-runs", "{\"scope\":[\"account\"]," + REASON
                + "}");
        assertThat(accepted.statusCode()).as(accepted.body()).isEqualTo(202);
        String id = OpsApi.json(accepted.body()).path("id").asString();
        assertThat(accepted.headers().firstValue("Location")).hasValue("/api/v1/reconciliation-runs/" + id);
        assertThat(jdbc.sql("SELECT trigger FROM recon.reconciliation_run WHERE id = CAST(:id AS uuid)")
                .param("id", id).query(String.class).single()).isEqualTo("OPERATOR");
    }

    @Test // TX-09 two-phase path (API-30): a rejected repair stores nothing, so its key can be used again
    void rejectedRepairReleasesItsKey() {
        String key = UUID.randomUUID().toString();
        HttpResponse<String> repair = send("POST", "/api/v1/reconciliation-diffs/" + DIFF_RELEASE + "/repair",
                token("sb-operator"), "{" + REASON + "}", actor(key));
        assertThat(repair.statusCode()).as(repair.body()).isEqualTo(409);
        assertThat(jdbc.sql("SELECT count(*) FROM platform.ops_command").query(Long.class).single()).isZero();
        HttpResponse<String> dismissal = send("POST", "/api/v1/reconciliation-diffs/" + DIFF_RELEASE + "/dismissal",
                token("sb-operator"), "{" + REASON + "}", actor(key));
        assertThat(dismissal.statusCode()).as(dismissal.body()).isEqualTo(200);
        assertThat(jdbc.sql("SELECT status FROM recon.reconciliation_diff WHERE id = :id").param("id", DIFF_RELEASE)
                .query(String.class).single()).isEqualTo("DISMISSED");
    }

    private HttpResponse<String> post(String path, String body) {
        return send("POST", path, token("sb-operator"), body, actor(UUID.randomUUID().toString()));
    }

    private HttpResponse<String> admin(String method, String path, String body) {
        return send(method, path, token("sb-admin"), body, actor(UUID.randomUUID().toString()));
    }

    private Map<String, Object> inbox(long id) {
        return jdbc.sql("SELECT source, event_type, status, attempts, entity_id FROM messaging.inbox_event "
                + "WHERE id = :id").param("id", id).query().singleRow();
    }

    private long audits(String action) {
        return jdbc.sql("SELECT count(*) FROM platform.audit_event WHERE action = :a").param("a", action)
                .query(Long.class).single();
    }
}
