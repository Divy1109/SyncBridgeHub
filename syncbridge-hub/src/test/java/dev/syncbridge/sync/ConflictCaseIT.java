package dev.syncbridge.sync;

import static org.assertj.core.api.Assertions.assertThat;

import dev.syncbridge.fixtures.AbstractHubIT;
import dev.syncbridge.fixtures.TestMeters;
import dev.syncbridge.platform.api.IdGenerator;
import dev.syncbridge.sync.application.FieldConflicts;
import dev.syncbridge.sync.application.FieldPolicyService;
import dev.syncbridge.sync.domain.ConflictCase;
import dev.syncbridge.sync.domain.ConflictResolver;
import dev.syncbridge.sync.domain.FieldPolicy;
import dev.syncbridge.sync.domain.GroupChange;
import dev.syncbridge.sync.domain.GroupHash;
import dev.syncbridge.sync.domain.GroupState;
import dev.syncbridge.sync.domain.PendingWrite;
import dev.syncbridge.sync.domain.Resolution;
import dev.syncbridge.sync.domain.Side;
import dev.syncbridge.sync.domain.SideState;
import dev.syncbridge.sync.domain.SyncRecord;
import dev.syncbridge.sync.port.ConflictCaseRepository;
import dev.syncbridge.sync.port.SyncRecordRepository;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

class ConflictCaseIT extends AbstractHubIT {

    static final String ACCOUNT = "001J000000NwCase01";
    static final Instant T0 = Instant.parse("2026-12-12T09:41:00Z");

    @Autowired
    FieldConflicts conflicts;
    @Autowired
    FieldPolicyService policies;
    @Autowired
    ConflictCaseRepository cases;
    @Autowired
    SyncRecordRepository records;
    @Autowired
    IdGenerator ids;
    @Autowired
    TransactionTemplate tx;
    @Autowired
    JdbcClient jdbc;
    @Autowired
    MeterRegistry meters;

    FieldPolicy lww;

    @BeforeEach
    void policy() {
        TestMeters.attach(meters);
        lww = policies.find("account", "shipping_address").orElseThrow();
    }

    // WF-10 / ENT-07: an escalated change opens one case; a newer conflicting change updates it, never a second one
    @Test
    void anEscalationOpensOneCaseAndALaterChangeUpdatesIt() {
        double before = TestMeters.count(meters, "syncbridge.conflicts.opened", "entity", "account",
                "group", "shipping_address");
        SyncRecord r = storedRecord(agreed(address("1 Old Road")).withSide(Side.ERP,
                side(address("3 Erp Avenue"), T0.plusMillis(600))));

        UUID first = apply(r, GroupChange.of(Side.SALESFORCE, address("2 Salesforce Street"), T0, null), 41L)
                .orElseThrow().id();
        UUID second = apply(reload(), GroupChange.of(Side.SALESFORCE, address("4 Later Lane"), T0.plusSeconds(20),
                null), 42L).orElseThrow().id();

        assertThat(second).isEqualTo(first);
        ConflictCase c = cases.find(first).orElseThrow();
        assertThat(c.status()).isEqualTo(ConflictCase.Status.OPEN);
        assertThat(c.strategyApplied()).isEqualTo("LAST_WRITER_WINS");
        assertThat(c.baseValues()).containsEntry("street", "1 Old Road");
        assertThat(c.sfValues()).containsEntry("street", "4 Later Lane");
        assertThat(c.erpValues()).containsEntry("street", "3 Erp Avenue");
        assertThat(c.triggerInboxEventId()).isEqualTo(42L);
        assertThat(jdbc.sql("SELECT count(*) FROM sync.conflict_case").query(Long.class).single()).isEqualTo(1);
        assertThat(TestMeters.count(meters, "syncbridge.conflicts.opened", "entity", "account",
                "group", "shipping_address") - before).isEqualTo(1);
        assertThat(TestMeters.gauge(meters, "syncbridge.conflicts.open")).isEqualTo(1);
    }

    // ENT-07 lifecycle: both sides reaching the same value on their own supersedes the open case
    @Test
    void agreementSupersedesTheOpenCase() {
        SyncRecord r = storedRecord(agreed(address("1 Old Road")).withSide(Side.ERP,
                side(address("3 Erp Avenue"), T0.plusMillis(600))));
        UUID id = apply(r, GroupChange.of(Side.SALESFORCE, address("2 Salesforce Street"), T0, null), 41L)
                .orElseThrow().id();

        apply(reload(), GroupChange.of(Side.SALESFORCE, address("3 Erp Avenue"), T0.plusSeconds(30), null), 43L);

        ConflictCase c = cases.find(id).orElseThrow();
        assertThat(c.status()).isEqualTo(ConflictCase.Status.SUPERSEDED);
        assertThat(c.resolvedAt()).isNotNull();
        assertThat(reload().group("shipping_address").baseHash()).isEqualTo(GroupHash.of(address("3 Erp Avenue")));
        assertThat(TestMeters.gauge(meters, "syncbridge.conflicts.open")).isZero();
    }

    // ENT-05: the extended group state (base values, per-side values, pending writes by side) survives the jsonb
    @Test
    void groupStateRoundTripsThroughTheSyncRecord() {
        Map<String, @Nullable String> withNull = address("5 Null State Road");
        withNull.put("state", null);
        GroupState s = agreed(withNull).withPending(new PendingWrite(Side.ERP, GroupHash.of(address("6 New")),
                address("6 New")));
        storedRecord(s);

        assertThat(reload().group("shipping_address")).isEqualTo(s);
    }

    // docs/10 §6 masking: the read-only role cannot read conflict values (addresses are PII)
    @Test
    void theReadOnlyRoleCannotReadConflictValues() {
        String sql = "SELECT has_column_privilege('syncbridge_readonly', 'sync.conflict_case', :column, 'SELECT')";
        assertThat(jdbc.sql(sql).param("column", "sf_values").query(Boolean.class).single()).isFalse();
        assertThat(jdbc.sql(sql).param("column", "base_values").query(Boolean.class).single()).isFalse();
        assertThat(jdbc.sql(sql).param("column", "status").query(Boolean.class).single()).isTrue();
    }

    private java.util.Optional<ConflictCase> apply(SyncRecord r, GroupChange change, long trigger) {
        return tx.execute(status -> {
            SyncRecord locked = records.findBySfIdForUpdate("account", ACCOUNT).orElseThrow();
            boolean open = conflicts.isOpen(locked.id(), "shipping_address");
            Resolution res = ConflictResolver.resolve(lww, locked.group("shipping_address"), change, open);
            SyncRecord next = locked.withGroup("shipping_address", res.state());
            assertThat(records.update(next)).isTrue();
            return conflicts.onResolution(next, "shipping_address", res, trigger, UUID.randomUUID());
        });
    }

    private SyncRecord storedRecord(GroupState state) {
        SyncRecord r = SyncRecord.newFromSalesforce(ids.newId(), "account", ACCOUNT)
                .withGroup("shipping_address", state);
        assertThat(records.insert(r)).isTrue();
        return reload();
    }

    private SyncRecord reload() {
        return tx.execute(s -> records.findBySfIdForUpdate("account", ACCOUNT).orElseThrow());
    }

    static GroupState agreed(Map<String, @Nullable String> values) {
        String h = GroupHash.of(values);
        return GroupState.empty().withSide(Side.SALESFORCE, new SideState(h, T0.minusSeconds(60).toString(), "1",
                values)).withSide(Side.ERP, new SideState(h, T0.minusSeconds(60).toString(), "1", values))
                .withBase(h, values);
    }

    static SideState side(Map<String, @Nullable String> values, Instant ts) {
        return new SideState(GroupHash.of(values), ts.toString(), "2", values);
    }

    static Map<String, @Nullable String> address(String street) {
        Map<String, @Nullable String> m = new LinkedHashMap<>();
        m.put("street", street);
        m.put("city", "Pune");
        m.put("state", "MH");
        m.put("postal_code", "411001");
        m.put("country", "IN");
        return m;
    }
}
