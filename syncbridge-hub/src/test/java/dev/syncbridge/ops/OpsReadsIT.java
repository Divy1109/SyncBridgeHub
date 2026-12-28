package dev.syncbridge.ops;

import static org.assertj.core.api.Assertions.assertThat;

import dev.syncbridge.fixtures.AbstractOpsApiIT;
import dev.syncbridge.fixtures.OpsApi;
import dev.syncbridge.ingest.api.IngestReads;
import dev.syncbridge.messaging.api.MessagingReads;
import dev.syncbridge.ops.application.OpsGauges;
import dev.syncbridge.platform.api.AuditActor;
import dev.syncbridge.platform.api.ClockPort;
import dev.syncbridge.platform.api.FlowControl;
import dev.syncbridge.platform.domain.FlowId;
import dev.syncbridge.recon.api.ReconReads;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;

/** T-6.3 read endpoints (docs/11 §4) over a seeded state: overview, masking, paging, filters and 404s. */
class OpsReadsIT extends AbstractOpsApiIT {

    private static final String CORR = "0193b8e2-7c41-7a10-9a8e-2f4c5d6e7f80";
    private static final UUID RECORD = UUID.fromString("0193b8e2-8a00-7c00-9000-00000000a001");
    private static final UUID CONFLICT = UUID.fromString("0193b8f2-0000-7000-8000-00000000cc01");
    private static final UUID DLQ = UUID.fromString("0193b8f2-0000-7000-8000-00000000dd01");
    private static final UUID SAGA = UUID.fromString("0193b8e2-7d02-7b3c-8d11-5a6b7c8d9e01");
    private static final String ACCOUNT = "001J000000NwTrAIAQ";

    @Autowired
    FlowControl flows;
    @Autowired
    IngestReads ingest;
    @Autowired
    MessagingReads messaging;
    @Autowired
    ReconReads recon;
    @Autowired
    ClockPort clock;
    @Autowired
    MeterRegistry meters;

    @BeforeEach
    void seed() {
        jdbc.sql("""
                INSERT INTO ingest.listener_checkpoint (channel, replay_id, last_event_commit_ts, last_received_at,
                       leader_epoch, updated_by)
                VALUES ('/event/SB_Order_Submitted__e', '\\x0102', now() - interval '12 seconds',
                        now() - interval '10 seconds', 3, 'test')""").update();
        String inbox = """
                INSERT INTO messaging.inbox_event (source, event_id, channel, entity, entity_id, event_type, payload,
                       payload_hash, correlation_id, status, received_at, last_error_code)
                VALUES ('SF_CDC', :e, '/data/AccountChangeEvent', 'account', :id, 'UPDATE', CAST(:p AS jsonb),
                        '\\x00', CAST(:c AS uuid), :s, now() - make_interval(secs => :age), :err)""";
        Object[][] events = {{"cdc-1", "PROCESSED", 400, null}, {"cdc-2", "RECEIVED", 90, null},
                {"cdc-3", "RECEIVED", 30, null}, {"cdc-4", "QUARANTINED", 20, "SF_VALIDATION"}};
        for (Object[] e : events) {
            jdbc.sql(inbox).param("e", e[0]).param("id", ACCOUNT).param("c", CORR).param("s", e[1])
                    .param("age", (double) (int) e[2]).param("err", e[3])
                    .param("p", "{\"ShippingStreet\":\"22 Mill Lane\",\"Email\":\"ops@northwind.example\"}").update();
        }
        jdbc.sql("""
                INSERT INTO messaging.outbox_event (message_id, command_id, destination, message_type, message_group_id,
                       aggregate_type, aggregate_id, payload, correlation_id, created_at)
                VALUES (gen_random_uuid(), gen_random_uuid(), 'ERP_COMMANDS', 'UpsertCustomerAddress', 'customer:x',
                        'customer', 'x', '{}', CAST(:c AS uuid), now() - interval '5 seconds')""")
                .param("c", CORR).update();
        jdbc.sql("""
                INSERT INTO messaging.dlq_message (id, queue_name, sqs_message_id, message_type, body, last_failure_code,
                       correlation_id)
                VALUES (:id, 'syncbridge-erp-commands-dlq.fifo', 'm-1', 'ReserveStock',
                        '{"orderId":"SO-000123","note":"call +91 98765 43210"}', 'ERP_VALIDATION', CAST(:c AS uuid))""")
                .param("id", DLQ).param("c", CORR).update();
        jdbc.sql("""
                INSERT INTO sync.sync_record (id, entity, sf_id, erp_id, status, group_state, version, last_synced_at,
                       last_correlation_id)
                VALUES (:id, 'account', :sf, 'C-000045', 'ACTIVE', CAST(:g AS jsonb), 7, now(), CAST(:c AS uuid))""")
                .param("id", RECORD).param("sf", ACCOUNT).param("c", CORR).param("g", """
                        {"shipping_address": {"baseHash": "9c1e", "base": {"street": "14 Harbour Road", "city": "Pune",
                         "postal_code": "411001", "country": "IN"}, "sf": {"hash": "9c1e"}, "erp": {"hash": "9c1e"}}}""")
                .update();
        jdbc.sql("""
                INSERT INTO sync.conflict_case (id, case_type, sync_record_id, entity, field_group, base_values,
                       sf_values, erp_values, strategy_applied, correlation_id)
                VALUES (:id, 'FIELD_CONFLICT', :r, 'account', 'shipping_address',
                        '{"street":"14 Harbour Road","postal_code":"411001"}', '{"street":"22 Mill Lane"}',
                        '{"street":"7 Station Road"}', 'MANUAL_REVIEW', CAST(:c AS uuid))""")
                .param("id", CONFLICT).param("r", RECORD).param("c", CORR).update();
        jdbc.sql("""
                INSERT INTO saga.saga_instance (id, saga_type, business_key, status, current_step, context,
                       correlation_id, source_inbox_event_id, step_deadline_at)
                VALUES (:id, 'ORDER', '006J000000NwTrAIAV', 'RUNNING', 'RESERVE_STOCK', '{"lineCount":2}',
                        CAST(:c AS uuid), 1, now() - interval '1 minute')""").param("id", SAGA).param("c", CORR).update();
        jdbc.sql("""
                INSERT INTO sfwriter.sf_write_request (sobject, operation, record_key, fields, lane, correlation_id,
                       created_at)
                VALUES ('Account', 'UPDATE', :sf, '{"ShippingStreet":"7 Station Road"}', 'LIVE', CAST(:c AS uuid),
                        now() - interval '4 seconds')""").param("sf", ACCOUNT).param("c", CORR).update();
        jdbc.sql("""
                INSERT INTO recon.reconciliation_run (id, trigger, scope, status, diffs_found, requested_by,
                       correlation_id, completed_at)
                VALUES ('0193b7a1-0000-7000-8000-000000000001', 'SCHEDULED', ARRAY['account'], 'COMPLETED', 2,
                        'system', gen_random_uuid(), now())""").update();
        flows.change(FlowId.SF_WRITE, false, "ERP maintenance window", AuditActor.system("test"),
                flows.get(FlowId.SF_WRITE).version());
    }

    @Test // TS-024 (FR-32): API-01 reports the seeded state
    void statusOverviewReportsTheSeededState() {
        JsonNode s = api.read("/api/v1/status", "sb-viewer");

        JsonNode channel = s.at("/listener/channels/0");
        assertThat(channel.get("channel").asString()).isEqualTo("/event/SB_Order_Submitted__e");
        assertThat(channel.get("lagSeconds").asLong()).as("read through 12 s ago (FC-48)").isBetween(12L, 60L);
        JsonNode b = s.get("backlogs");
        assertThat(b.get("inboxPending").asLong()).isEqualTo(2);
        assertThat(b.get("inboxOldestAgeSeconds").asLong()).isBetween(90L, 150L);
        assertThat(b.get("inboxQuarantined").asLong()).isEqualTo(1);
        assertThat(b.get("outboxUnpublished").asLong()).isEqualTo(1);
        assertThat(b.get("sfWritesPending").asLong()).isEqualTo(1);
        assertThat(b.get("sfWritesOldestAgeSeconds").asLong()).isBetween(4L, 60L);
        assertThat(s.at("/dlq/open").asLong()).isEqualTo(1);
        assertThat(s.at("/conflicts/open").asLong()).isEqualTo(1);
        assertThat(s.at("/sagas/running").asLong()).isEqualTo(1);
        assertThat(s.at("/sagas/stuck").asLong()).isEqualTo(1);
        assertThat(s.at("/governor/sharePercent").asInt()).isEqualTo(50);
        assertThat(s.get("flows")).hasSize(7);
        assertThat(s.get("flows").valueStream().filter(f -> f.get("flowId").asString().equals("sf-write")).findFirst()
                .orElseThrow().get("state").asString()).isEqualTo("PAUSED");
        assertThat(s.at("/lastReconciliation/diffsFound").asInt()).isEqualTo(2);

        JsonNode channels = api.read("/api/v1/listener/channels", "sb-viewer");
        assertThat(channels.at("/items/0/eventsLast24h").asLong()).isZero(); // the seeded events are CDC
        assertThat(channels.at("/items/0/replayIdBase64").asString()).isEqualTo("AQI=");
    }

    @Test // docs/16 §3.1, ALR-04–07, ALR-12, ALR-18: the exported gauges read the same seeded state as API-01
    void exportedGaugesReadTheSeededState() {
        OpsGauges gauges = new OpsGauges(ingest, messaging, recon, flows, clock, Duration.ZERO);
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        gauges.bindTo(registry);

        assertThat(registry.get("syncbridge.listener.lag.seconds").tag("channel", "/event/SB_Order_Submitted__e")
                .gauge().value()).as("read through 12 s ago (FC-48)").isBetween(12.0, 60.0);
        assertThat(registry.get("syncbridge.listener.lag.seconds").tag("channel", "/data/AccountChangeEvent")
                .gauge().value()).isNaN(); // no checkpoint yet: not exported
        assertThat(registry.get("syncbridge.inbox.oldest.age.seconds").gauge().value()).isBetween(90.0, 150.0);
        assertThat(registry.get("syncbridge.inbox.quarantined").gauge().value()).isEqualTo(1.0);
        assertThat(registry.get("syncbridge.outbox.oldest.age.seconds").gauge().value()).isBetween(5.0, 60.0);
        assertThat(registry.get("syncbridge.recon.last.success.age.hours").gauge().value()).isBetween(0.0, 0.1);
        assertThat(registry.get("syncbridge.flows.paused.max.age.seconds").gauge().value()).isBetween(0.0, 60.0);

        // the application context registers the same gauges, the loop heartbeat and the ops-api counters
        for (String name : List.of("syncbridge.inbox.quarantined", "syncbridge.loops.heartbeat.max.age.seconds",
                "syncbridge.recon.last.success.age.hours", "syncbridge.certificates.min.days.left")) {
            assertThat(meters.find(name).gauge()).as(name).isNotNull();
        }
    }

    @Test // TS-017 (FR-31, NFR-11): values masked for viewers, plain for operators
    void viewerResponsesAreMaskedAndOperatorResponsesAreNot() {
        HttpResponse<String> viewer = get("/api/v1/sync-records/" + RECORD, token("sb-viewer"));
        assertThat(viewer.headers().firstValue("X-SB-Masked")).contains("true");
        JsonNode v = OpsApi.json(viewer.body());
        assertThat(v.at("/groups/shipping_address/base/street").asString()).isEqualTo("••• ad");
        assertThat(v.at("/groups/shipping_address/base/postal_code").asString()).isEqualTo("•••");
        assertThat(v.at("/groups/shipping_address/base/country").asString()).isEqualTo("IN");
        assertThat(v.get("blockedInboxEvents").asLong()).isEqualTo(1);
        assertThat(v.get("pendingWrites")).hasSize(1);
        assertThat(v.at("/pendingWrites/0/fields/ShippingStreet").asString()).isEqualTo("••• ad");

        HttpResponse<String> operator = get("/api/v1/sync-records/" + RECORD, token("sb-operator"));
        assertThat(operator.headers().firstValue("X-SB-Masked")).isEmpty();
        assertThat(OpsApi.json(operator.body()).at("/groups/shipping_address/base/street").asString())
                .isEqualTo("14 Harbour Road");

        assertThat(api.read("/api/v1/conflicts/" + CONFLICT, "sb-viewer").at("/salesforce/street").asString())
                .isEqualTo("••• ne");
        assertThat(api.read("/api/v1/conflicts/" + CONFLICT, "sb-admin").at("/salesforce/street").asString())
                .isEqualTo("22 Mill Lane");
        JsonNode dlq = api.read("/api/v1/dlq-messages/" + DLQ, "sb-viewer");
        assertThat(dlq.at("/body/orderId").asString()).isEqualTo("SO-000123");
        assertThat(dlq.at("/body/note").asString()).doesNotContain("98765");

        assertThat(get("/api/v1/inbox-events?include=payload", token("sb-viewer")).statusCode()).isEqualTo(403);
        JsonNode payloads = api.read("/api/v1/inbox-events?include=payload&limit=1", "sb-operator");
        assertThat(payloads.at("/items/0/payload/Email").asString()).isEqualTo("ops@northwind.example");
        assertThat(api.read("/api/v1/inbox-events?limit=1", "sb-viewer").at("/items/0").has("payload")).isFalse();
    }

    @Test // docs/11 §2.4: cursor pages are stable and complete; filters narrow
    void listsPageWithCursorsAndFilter() {
        JsonNode first = api.read("/api/v1/inbox-events?limit=3", "sb-viewer");
        assertThat(first.get("items")).hasSize(3);
        String cursor = first.get("nextCursor").asString();
        JsonNode second = api.read("/api/v1/inbox-events?limit=3&cursor=" + cursor, "sb-viewer");
        assertThat(second.get("items")).hasSize(1);
        assertThat(second.get("nextCursor").isNull()).isTrue();
        assertThat(second.at("/items/0/eventId").asString()).isEqualTo("cdc-1");

        assertThat(api.read("/api/v1/inbox-events?status=QUARANTINED", "sb-viewer").get("items")).hasSize(1);
        assertThat(api.read("/api/v1/sync-records?correlationId=" + CORR, "sb-viewer").get("items")).hasSize(1);
        assertThat(api.read("/api/v1/sync-records?hasOpenConflict=false", "sb-viewer").get("items")).isEmpty();
        assertThat(api.read("/api/v1/sagas?stuck=true", "sb-viewer").get("items")).hasSize(1);
        assertThat(api.read("/api/v1/dlq-messages?queue=events", "sb-viewer").get("items")).isEmpty();
        assertThat(api.read("/api/v1/conflicts", "sb-viewer").at("/items/0/id").asString()).isEqualTo(CONFLICT.toString());
        assertThat(api.read("/api/v1/field-policies", "sb-viewer").get("items")).hasSize(5);
        assertThat(api.read("/api/v1/governor", "sb-viewer").get("lanes")).hasSize(3);
        assertThat(api.read("/api/v1/audit-events?action=FLOW_PAUSED", "sb-operator").get("items")).hasSize(1);

        assertThat(get("/api/v1/inbox-events?cursor=bm90LWEtY3Vyc29y", token("sb-viewer")).body())
                .contains("\"code\":\"validation-failed\"");
        assertThat(get("/api/v1/inbox-events?limit=101", token("sb-viewer")).statusCode()).isEqualTo(400);
    }

    @Test // docs/11 §2.9: unknown IDs are 404 not-found
    void unknownIdsAreNotFound() {
        String id = UUID.randomUUID().toString();
        for (String path : new String[] {"/sync-records/" + id, "/sync-records/" + id + "/timeline", "/sagas/" + id,
                "/dlq-messages/" + id, "/conflicts/" + id, "/reconciliation-runs/" + id,
                "/reconciliation-runs/" + id + "/diffs", "/backfills/" + id}) {
            HttpResponse<String> r = get("/api/v1" + path, token("sb-viewer"));
            assertThat(r.statusCode()).as(path).isEqualTo(404);
            assertThat(r.body()).as(path).contains("\"code\":\"not-found\"");
        }
    }

    @Test // API-12 and API-28 detail shapes
    void detailsCarryStepsAndCounters() {
        JsonNode saga = api.read("/api/v1/sagas/" + SAGA, "sb-operator");
        assertThat(saga.get("currentStep").asString()).isEqualTo("RESERVE_STOCK");
        assertThat(saga.get("steps")).isEmpty();
        assertThat(saga.at("/context/lineCount").asInt()).isEqualTo(2);
        JsonNode run = api.read("/api/v1/reconciliation-runs/0193b7a1-0000-7000-8000-000000000001", "sb-viewer");
        assertThat(run.get("status").asString()).isEqualTo("COMPLETED");
        assertThat(run.get("diffsByType").isObject()).isTrue();
        assertThat(api.read("/api/v1/reconciliation-runs", "sb-viewer").get("items")).hasSize(1);
        assertThat(api.read("/api/v1/traces/" + CORR, "sb-viewer").get("entries").size()).isGreaterThanOrEqualTo(5);
        assertThat(api.read("/api/v1/sync-records", "sb-viewer").at("/items/0/openConflicts").asLong()).isEqualTo(1);
    }
}
