package dev.syncbridge.platform;

import static org.assertj.core.api.Assertions.assertThat;

import dev.syncbridge.fixtures.AbstractHubIT;
import dev.syncbridge.fixtures.TestDatabase;
import dev.syncbridge.platform.api.ClockPort;
import dev.syncbridge.platform.api.LeaseService;
import dev.syncbridge.platform.api.RetentionTarget;
import dev.syncbridge.platform.application.RetentionJob;
import io.micrometer.core.instrument.MeterRegistry;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.support.CronExpression;

/** WF-17 / FR-42: what the daily purge deletes and what it never touches (docs/10 §8). */
class RetentionIT extends AbstractHubIT {

    @Autowired
    RetentionJob retention;
    @Autowired
    List<RetentionTarget> targets;
    @Autowired
    LeaseService leases;
    @Autowired
    ClockPort clockPort;
    @Autowired
    MeterRegistry meters;

    /** Rows named {@code purge-*} are past their period and finished; every other row must stay. */
    private static final String[] PLANT = {
        // inbox: finished rows after 30 days; pending and quarantined rows never
        """
        INSERT INTO messaging.inbox_event (source, event_id, entity, entity_id, event_type, payload, payload_hash,
            correlation_id, status, received_at, processed_at, updated_at)
        SELECT 'SF_CDC', tag, 'account', '001J000000NwTrAIAQ', 'UPDATE', '{}', decode('00', 'hex'),
            gen_random_uuid(), status, now() - age, CASE WHEN status = 'PROCESSED' THEN now() - age END, now() - age
        FROM (VALUES ('purge-processed', 'PROCESSED', interval '31 days'), ('purge-stale', 'STALE', interval '40 days'),
                     ('keep-recent', 'PROCESSED', interval '29 days'), ('keep-received', 'RECEIVED', interval '60 days'),
                     ('keep-fetch', 'NEEDS_FETCH', interval '60 days'),
                     ('keep-quarantined', 'QUARANTINED', interval '60 days')) v(tag, status, age)""",
        """
        INSERT INTO messaging.inbox_duplicate (source, event_id, entity, entity_id, received_at)
        VALUES ('SF_CDC', 'purge-dup', 'account', 'x', now() - interval '31 days'),
               ('SF_CDC', 'keep-dup', 'account', 'x', now() - interval '29 days')""",
        """
        INSERT INTO messaging.outbox_event (message_id, command_id, destination, message_type, message_group_id,
            aggregate_type, aggregate_id, payload, correlation_id, created_at, published_at)
        SELECT gen_random_uuid(), gen_random_uuid(), 'ERP_COMMANDS', 'CreateSalesOrder', 'g', 'order', tag, '{}',
            gen_random_uuid(), now() - interval '60 days', now() - published
        FROM (VALUES ('purge-published', interval '8 days'), ('keep-published', interval '6 days'),
                     ('keep-unpublished', NULL::interval)) v(tag, published)""",
        """
        INSERT INTO messaging.message_failure (source_kind, source_ref, attempt, error_class, error_code, occurred_at)
        VALUES ('INBOX_EVENT', 'purge-failure', 1, 'RETRYABLE', 'ERP_5XX', now() - interval '31 days'),
               ('INBOX_EVENT', 'keep-failure', 1, 'RETRYABLE', 'ERP_5XX', now() - interval '29 days')""",
        """
        INSERT INTO messaging.dlq_message (id, queue_name, sqs_message_id, body, status, actioned_at, updated_at, ingested_at)
        SELECT gen_random_uuid(), 'syncbridge-erp-commands-dlq.fifo', tag, '{}', status, now() - age, now() - age, now() - interval '200 days'
        FROM (VALUES ('purge-discarded', 'DISCARDED', interval '91 days'), ('keep-replayed', 'REPLAYED', interval '89 days'),
                     ('keep-new', 'NEW', interval '200 days'),
                     ('keep-requested', 'REPLAY_REQUESTED', interval '200 days')) v(tag, status, age)""",
        // writes: succeeded after 7 days, failed after 30; pending and in-flight never
        """
        INSERT INTO sfwriter.sf_write_request (sobject, operation, record_key, fields, lane, correlation_id, status,
            created_at, updated_at, completed_at)
        SELECT 'Account', 'UPDATE', tag, '{}', 'LIVE', gen_random_uuid(), status, now() - interval '90 days',
            now() - age, CASE WHEN status IN ('SUCCEEDED', 'FAILED') THEN now() - age END
        FROM (VALUES ('purge-succeeded', 'SUCCEEDED', interval '8 days'), ('keep-failed', 'FAILED', interval '8 days'),
                     ('purge-failed', 'FAILED', interval '31 days'), ('keep-pending', 'PENDING', interval '90 days'),
                     ('keep-inflight', 'IN_FLIGHT', interval '90 days')) v(tag, status, age)""",
        // sagas: finished after 400 days (with steps); one waiting for attention never
        """
        INSERT INTO saga.saga_instance (id, saga_type, business_key, context, correlation_id, source_inbox_event_id,
            status, started_at, completed_at, created_at, updated_at)
        SELECT gen_random_uuid(), 'ORDER', tag, '{}', gen_random_uuid(), 1, status, now() - age,
            CASE WHEN status <> 'NEEDS_ATTENTION' THEN now() - age END, now() - age, now() - age
        FROM (VALUES ('purge-saga', 'COMPLETED', interval '401 days'), ('keep-compensated', 'COMPENSATED', interval '399 days'),
                     ('keep-attention', 'NEEDS_ATTENTION', interval '500 days')) v(tag, status, age)""",
        """
        INSERT INTO saga.saga_step_log (saga_id, step, status)
        SELECT id, 'CREATE_ORDER', 'SUCCEEDED' FROM saga.saga_instance""",
        // conflict cases: closed after 400 days; open never
        """
        INSERT INTO sync.sync_record (id, entity, erp_id) VALUES (gen_random_uuid(), 'account', 'C-000045')""",
        """
        INSERT INTO sync.conflict_case (id, case_type, sync_record_id, entity, field_group, strategy_applied, status,
            resolution, resolved_at, correlation_id, created_at, updated_at)
        SELECT gen_random_uuid(), 'FIELD_CONFLICT', r.id, 'account', 'shipping_address', v.tag, v.status,
            CASE WHEN v.status = 'RESOLVED' THEN 'TAKE_ERP' END, CASE WHEN v.status <> 'OPEN' THEN now() - v.age END,
            gen_random_uuid(), now() - v.age, now() - v.age
        FROM sync.sync_record r, (VALUES ('purge-resolved', 'RESOLVED', interval '401 days'),
                     ('keep-dismissed', 'DISMISSED', interval '399 days'),
                     ('keep-open', 'OPEN', interval '500 days')) v(tag, status, age)""",
        // backfill runs: finished after 90 days; active never
        """
        INSERT INTO ingest.backfill_run (id, trigger, entity, window_start, window_end, requested_by, correlation_id,
            status, method, created_at, updated_at, completed_at)
        SELECT gen_random_uuid(), 'GAP_EVENT', entity, now() - interval '1 year', now() - interval '200 days', tag,
            gen_random_uuid(), status, CASE WHEN status = 'COMPLETED' THEN 'REST_QUERY' END, now() - age, now() - age,
            CASE WHEN status IN ('COMPLETED', 'FAILED') THEN now() - age END
        FROM (VALUES ('purge-backfill', 'COMPLETED', 'account', interval '91 days'),
                     ('keep-backfill', 'FAILED', 'account', interval '89 days'),
                     ('keep-running', 'RUNNING', 'opportunity', interval '200 days')) v(tag, status, entity, age)""",
        // reconciliation: runs after 90 days with their diffs, except a run with a diff still open
        """
        INSERT INTO recon.reconciliation_run (id, trigger, scope, requested_by, correlation_id, status, started_at,
            completed_at, updated_at)
        SELECT gen_random_uuid(), 'SCHEDULED', '{price}', tag, gen_random_uuid(), status, now() - age,
            CASE WHEN status <> 'RUNNING' THEN now() - age END, now() - age
        FROM (VALUES ('purge-run', 'COMPLETED', interval '91 days'), ('purge-run-repaired', 'COMPLETED', interval '91 days'),
                     ('keep-run-open-diff', 'COMPLETED', interval '91 days'), ('keep-run', 'FAILED', interval '89 days'),
                     ('keep-running', 'RUNNING', interval '100 days')) v(tag, status, age)""",
        """
        INSERT INTO recon.reconciliation_diff (id, run_id, entity, erp_id, diff_type, repair_action, status, verified_at)
        SELECT gen_random_uuid(), id, 'price', requested_by, 'FIELD_MISMATCH', 'WRITE_TO_SALESFORCE',
            CASE requested_by WHEN 'purge-run-repaired' THEN 'REPAIRED' ELSE 'OPEN' END,
            CASE requested_by WHEN 'purge-run-repaired' THEN now() - interval '91 days' END
        FROM recon.reconciliation_run WHERE requested_by IN ('purge-run-repaired', 'keep-run-open-diff')""",
        // audit: after 400 days
        """
        INSERT INTO platform.audit_event (actor_type, action, target_type, target_id, outcome, occurred_at)
        VALUES ('SYSTEM', 'TEST', 'test', 'purge-audit', 'SUCCEEDED', now() - interval '401 days'),
               ('SYSTEM', 'TEST', 'test', 'keep-audit', 'SUCCEEDED', now() - interval '399 days')"""
    };

    /** Table → column that holds the planted tag. */
    private static final Map<String, String> TAGS = Map.ofEntries(
            Map.entry("messaging.inbox_event", "event_id"), Map.entry("messaging.inbox_duplicate", "event_id"),
            Map.entry("messaging.outbox_event", "aggregate_id"), Map.entry("messaging.message_failure", "source_ref"),
            Map.entry("messaging.dlq_message", "sqs_message_id"), Map.entry("sfwriter.sf_write_request", "record_key"),
            Map.entry("saga.saga_instance", "business_key"), Map.entry("sync.conflict_case", "strategy_applied"),
            Map.entry("ingest.backfill_run", "requested_by"), Map.entry("recon.reconciliation_run", "requested_by"),
            Map.entry("platform.audit_event", "target_id"));

    @Test // TS-132 (FC-32): only finished rows past their period go, also while pending rows are locked by workers
    void neverDeletesPendingWork() throws SQLException {
        plant(PLANT);
        Map<String, Set<String>> before = tags();

        RetentionJob.Result result;
        try (Connection worker = DriverManager.getConnection(TestDatabase.jdbcUrl(), TestDatabase.APP,
                TestDatabase.TEST_PASSWORD_APP)) {
            worker.setAutoCommit(false); // a writer and an inbox worker hold their claimed rows meanwhile
            try (Statement s = worker.createStatement()) {
                s.execute("SELECT 1 FROM sfwriter.sf_write_request WHERE record_key = 'keep-inflight' FOR UPDATE");
                s.execute("SELECT 1 FROM messaging.inbox_event WHERE event_id = 'keep-received' FOR UPDATE");
            }
            result = retention.runOnce();
            worker.rollback();
        }

        assertThat(result.failedTables()).isEmpty();
        assertThat(result.complete()).isTrue();
        Map<String, Set<String>> after = tags();
        assertThat(after.keySet()).containsExactlyInAnyOrderElementsOf(TAGS.keySet());
        after.forEach((table, kept) -> {
            Set<String> expected = new TreeSet<>(before.get(table));
            expected.removeIf(t -> t.startsWith("purge-"));
            assertThat(kept).as(table).isEqualTo(expected);
            assertThat(result.deleted().get(table)).as(table).isEqualTo(before.get(table).size() - expected.size());
        });
        assertThat(result.total()).isEqualTo(14); // 2 inbox, 2 writes, 2 runs and one in each other table
        assertThat(count("SELECT count(*) FROM saga.saga_step_log")).isEqualTo(2); // the purged saga's step went too
        assertThat(jdbc("SELECT erp_id FROM recon.reconciliation_diff")).containsExactly("keep-run-open-diff");

        assertThat(retention.runOnce().total()).isZero(); // a second run finds nothing more
    }

    @Test // WF-17 limits and metric: batches with a pause between them; at the time limit the run stops and the next carries on
    void purgesInBatchesAndStopsAtTheTimeLimit() throws SQLException {
        plant("""
                INSERT INTO messaging.outbox_event (message_id, command_id, destination, message_type, message_group_id,
                    aggregate_type, aggregate_id, payload, correlation_id, created_at, published_at)
                SELECT gen_random_uuid(), gen_random_uuid(), 'ERP_COMMANDS', 'CreateSalesOrder', 'g', 'order',
                    'purge-' || n, '{}', gen_random_uuid(), now() - interval '9 days', now() - interval '8 days'
                FROM generate_series(1, 5) n""");
        List<Duration> pauses = new ArrayList<>();
        var counted = new io.micrometer.core.instrument.simple.SimpleMeterRegistry();
        RetentionJob small = new RetentionJob(outboxOnly(), leases, clockPort, counted,
                CronExpression.parse("0 0 23 * * *"),
                new RetentionJob.Settings(2, Duration.ofMillis(200), Duration.ofMinutes(15), Duration.ofMinutes(2)),
                d -> {
                    pauses.add(d);
                    clock.advance(Duration.ofMinutes(10)); // each batch takes long: the limit is reached after two
                });

        RetentionJob.Result first = small.runOnce();
        assertThat(first.complete()).isFalse();
        assertThat(first.deleted()).containsEntry("messaging.outbox_event", 4L);
        assertThat(pauses).containsExactly(Duration.ofMillis(200), Duration.ofMillis(200));

        RetentionJob.Result next = small.runOnce();
        assertThat(next.complete()).isTrue();
        assertThat(next.deleted()).containsEntry("messaging.outbox_event", 1L);
        assertThat(count("SELECT count(*) FROM messaging.outbox_event")).isZero();
        assertThat(counted.counter("syncbridge.retention.deleted", "table", "messaging.outbox_event").count())
                .isEqualTo(5.0); // WF-17 metric, per table
    }

    @Test // WF-17 trigger: the first scheduled time after start-up runs once, under lease retention
    void runsOnceAtTheScheduledTime() {
        RetentionJob scheduled = new RetentionJob(outboxOnly(), leases, clockPort, meters,
                CronExpression.parse("0 0 23 * * *"),
                new RetentionJob.Settings(10, Duration.ZERO, Duration.ofMinutes(15), Duration.ofMinutes(2)), d -> { });

        assertThat(scheduled.tick()).isEmpty(); // 09:41 UTC: not due
        clock.advance(Duration.ofHours(13).plusMinutes(20)); // 23:01
        assertThat(scheduled.tick()).isPresent();
        assertThat(scheduled.tick()).isEmpty(); // taken for today
        assertThat(leases.current(RetentionJob.LEASE)).isPresent();
    }

    private List<RetentionTarget> outboxOnly() {
        RetentionTarget messaging = targets.stream().filter(t -> t.tables().contains("messaging.outbox_event"))
                .findFirst().orElseThrow();
        return List.of(new RetentionTarget() {
            @Override
            public List<String> tables() {
                return List.of("messaging.outbox_event");
            }

            @Override
            public int purgeBatch(String table, int limit) {
                return messaging.purgeBatch(table, limit);
            }
        });
    }

    private Map<String, Set<String>> tags() throws SQLException {
        Map<String, Set<String>> all = new java.util.TreeMap<>();
        for (var e : TAGS.entrySet()) {
            all.put(e.getKey(), new TreeSet<>(jdbc("SELECT " + e.getValue() + " FROM " + e.getKey())));
        }
        return all;
    }

    private static void plant(String... statements) throws SQLException {
        try (Connection c = migrator(); Statement s = c.createStatement()) {
            for (String sql : statements) {
                s.execute(sql);
            }
        }
    }

    private static List<String> jdbc(String sql) throws SQLException {
        List<String> out = new ArrayList<>();
        try (Connection c = migrator(); Statement s = c.createStatement(); var rs = s.executeQuery(sql)) {
            while (rs.next()) {
                out.add(rs.getString(1));
            }
        }
        return out;
    }

    private static long count(String sql) throws SQLException {
        return Long.parseLong(jdbc(sql).getFirst());
    }

    private static Connection migrator() throws SQLException {
        return DriverManager.getConnection(TestDatabase.jdbcUrl(), TestDatabase.MIGRATOR,
                TestDatabase.TEST_PASSWORD_MIGRATOR);
    }
}
