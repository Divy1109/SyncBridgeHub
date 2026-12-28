package dev.syncbridge.sync;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import dev.syncbridge.fixtures.AbstractInboxIT;
import dev.syncbridge.fixtures.Northwind;
import dev.syncbridge.sync.domain.CanonicalAddress;
import dev.syncbridge.sync.domain.GroupHash;
import dev.syncbridge.sync.domain.GroupState;
import dev.syncbridge.sync.domain.SideState;
import dev.syncbridge.sync.domain.SyncRecord;
import dev.syncbridge.sync.domain.SyncStatus;
import dev.syncbridge.sync.port.SyncRecordRepository;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * FC-27: the hub wrote an address to Salesforce (its hash stored as the Salesforce side, docs/12 §2.5 step 2) and the
 * CDC echo of that write comes back. Echo needs both evidence and equal values (FR-05).
 */
class EchoSuppressionIT extends AbstractInboxIT {

    private static final Instant WRITTEN = Instant.parse("2026-12-12T09:00:00Z");

    @Autowired
    SyncRecordRepository records;

    @BeforeEach
    void hubWroteTheAddress() {
        String hash = GroupHash.ofAddress(new CanonicalAddress("14 Harbour Road", "Pune", "MH", "411001", "IN"));
        records.insert(new SyncRecord(UUID.randomUUID(), "account", Northwind.ACCOUNT_NORTHWIND, "C-000045",
                SyncStatus.ACTIVE, Map.of("shipping_address",
                        GroupState.empty().withSf(new SideState(hash, WRITTEN.toString(), WRITTEN.toString()))),
                WRITTEN.toString(), 3L, 0, WRITTEN, UUID.randomUUID()));
    }

    @Test
    void ownWriteDoesNotLoop() { // TS-127, FC-27, FR-05
        long echo = store(AccountEvent.address("echo-1", Northwind.ACCOUNT_NORTHWIND, WRITTEN.plusSeconds(1),
                INTEGRATION_USER, HUB_ORIGIN, "14 Harbour Road", "Pune"));

        processor.start();

        await().until(() -> status(echo).equals("ECHO"));
        assertThat(note(echo)).contains("shipping_address");
        assertThat(recordVersion(Northwind.ACCOUNT_NORTHWIND)).as("no effect from an echo").isZero();
    }

    @Test
    void integrationUserChangingOtherValuesIsProcessed() { // docs/12 §2.3: another tool using the same user
        long change = store(AccountEvent.address("echo-2", Northwind.ACCOUNT_NORTHWIND, WRITTEN.plusSeconds(1),
                INTEGRATION_USER, UI_ORIGIN, "7 Dock Street", "Mumbai"));

        processor.start();

        await().until(() -> status(change).equals("PROCESSED"));
        assertThat(recordVersion(Northwind.ACCOUNT_NORTHWIND)).isEqualTo(1);
    }

    @Test
    void sameValuesFromAPersonAreNotAnEcho() { // changeOrigin and commitUser are both required evidence
        long human = store(AccountEvent.address("echo-3", Northwind.ACCOUNT_NORTHWIND, WRITTEN.plusSeconds(1),
                Northwind.USER_SUBMITTER, UI_ORIGIN, "14 Harbour Road", "Pune"));

        processor.start();

        await().until(() -> status(human).equals("PROCESSED"));
    }

    @Test
    void syncBridgeClientTagWithEqualValuesIsAnEcho() { // FR-05: changeOrigin names the hub's client
        long tagged = store(AccountEvent.address("echo-4", Northwind.ACCOUNT_NORTHWIND, WRITTEN.plusSeconds(1),
                "005J0000007OthrAAA", HUB_ORIGIN, "14 Harbour Road", "Pune"));

        processor.start();

        await().until(() -> status(tagged).equals("ECHO"));
    }
}
